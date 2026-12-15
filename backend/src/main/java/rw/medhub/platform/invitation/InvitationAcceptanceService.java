package rw.medhub.platform.invitation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.tenant.TenantContext;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * Accepts an invitation using a verified OIDC identity. Capability resolution
 * happens before tenant RLS is established; all invitation and membership
 * reads/writes then run under the tenant-aware transaction manager.
 */
@Service
public class InvitationAcceptanceService {

    private final JdbcTemplate jdbcTemplate;
    private final InvitationTokenService tokenService;
    private final AuditEventService auditEventService;
    private final InvitationRateLimitService rateLimitService;
    private final TransactionTemplate transactionTemplate;

    public InvitationAcceptanceService(
            JdbcTemplate jdbcTemplate,
            InvitationTokenService tokenService,
            AuditEventService auditEventService,
            InvitationRateLimitService rateLimitService,
            PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.tokenService = tokenService;
        this.auditEventService = auditEventService;
        this.rateLimitService = rateLimitService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * The JWT must already have been cryptographically validated by the
     * configured resource server. Email is trusted only when email_verified
     * is the literal boolean true.
     */
    public AcceptanceResult accept(String rawToken, Jwt jwt, String remoteAddress) {
        return acceptDetailed(rawToken, jwt, remoteAddress).result();
    }

    /**
     * Returns the tenant identifier only after successful acceptance. This
     * lets the authenticated invitee enter the tenant selector without
     * exposing tenant information for invalid or expired tokens.
     */
    public AcceptanceOutcome acceptDetailed(String rawToken, Jwt jwt, String remoteAddress) {
        if (TenantContext.getTenantId() != null) {
            throw new IllegalStateException("Invitation acceptance must start without a tenant context");
        }
        if (!StringUtils.hasText(rawToken) || rawToken.length() < 32 || rawToken.length() > 512) {
            return new AcceptanceOutcome(AcceptanceResult.INVALID, null);
        }

        String tokenHash = tokenService.hashToken(rawToken);
        if (!rateLimitService.allow(remoteAddress, tokenHash)) {
            return new AcceptanceOutcome(AcceptanceResult.RATE_LIMITED, null);
        }

        VerifiedIdentity identity = verifiedIdentity(jwt);
        if (identity == null) {
            return new AcceptanceOutcome(AcceptanceResult.INVALID, null);
        }

        List<Capability> capabilities = jdbcTemplate.query("""
                select invitation_id, tenant_id
                  from medhub_resolve_invitation_capability(?)
                """, (rs, rowNum) -> new Capability(
                    rs.getObject("invitation_id", UUID.class),
                    rs.getObject("tenant_id", UUID.class)), tokenHash);

        if (capabilities.size() != 1) {
            return new AcceptanceOutcome(AcceptanceResult.INVALID, null);
        }

        Capability capability = capabilities.getFirst();
        TenantContext.setTenantId(capability.tenantId());
        try {
            AcceptanceResult result = transactionTemplate.execute(status ->
                    acceptWithinTenant(capability, tokenHash, identity));
            return new AcceptanceOutcome(result, result == AcceptanceResult.ACCEPTED
                    ? capability.tenantId() : null);
        } finally {
            TenantContext.clear();
        }
    }

    private AcceptanceResult acceptWithinTenant(
            Capability capability, String tokenHash, VerifiedIdentity identity) {
        List<Invitation> invitations = jdbcTemplate.query("""
                select id, tenant_id, invited_email, status, expires_at,
                       invited_role_id, invited_facility_id
                  from tenant_invitations
                 where id = ?
                   and tenant_id = ?
                   and token_hash = ?
                 for update
                """, (rs, rowNum) -> new Invitation(
                    rs.getObject("id", UUID.class),
                    rs.getObject("tenant_id", UUID.class),
                    rs.getString("invited_email"),
                    rs.getString("status"),
                    rs.getTimestamp("expires_at").toInstant(),
                    rs.getObject("invited_role_id", UUID.class),
                    rs.getObject("invited_facility_id", UUID.class)),
                capability.invitationId(), capability.tenantId(), tokenHash);

        if (invitations.size() != 1) {
            return AcceptanceResult.INVALID;
        }

        Invitation invitation = invitations.getFirst();
        if (!"PENDING".equals(invitation.status())) {
            return AcceptanceResult.INVALID;
        }
        if (!invitation.expiresAt().isAfter(Instant.now())) {
            jdbcTemplate.update("""
                    update tenant_invitations
                       set status = 'EXPIRED'
                     where id = ? and tenant_id = ? and status = 'PENDING'
                    """, invitation.id(), invitation.tenantId());
            jdbcTemplate.update("""
                    update invitation_delivery_outbox
                       set status = 'CANCELLED',
                           payload_ciphertext = ''::bytea,
                           payload_erased_at = now(),
                           lease_owner = null,
                           lease_expires_at = null,
                           updated_at = now()
                     where tenant_id = ? and invitation_id = ?
                       and status in ('PENDING', 'RETRY', 'PROCESSING', 'DEAD_LETTER')
                    """, invitation.tenantId(), invitation.id());
            return AcceptanceResult.EXPIRED;
        }
        if (!identity.email().equals(normalizeEmail(invitation.invitedEmail()))) {
            return AcceptanceResult.INVALID;
        }
        if (invitation.roleId() == null) {
            // Pre-Phase 1.3 invitations have no approved role and are not accepted.
            return AcceptanceResult.INVALID;
        }

        List<String> roleScopes = jdbcTemplate.queryForList("""
                select scope
                  from tenant_roles
                 where tenant_id = ? and id = ? and is_active = true
                """, String.class, invitation.tenantId(), invitation.roleId());
        if (roleScopes.size() != 1) {
            return AcceptanceResult.INVALID;
        }
        String roleScope = roleScopes.getFirst();

        if ("FACILITY".equals(roleScope) != (invitation.facilityId() != null)) {
            return AcceptanceResult.INVALID;
        }
        if (invitation.facilityId() != null) {
            Boolean activeFacility = jdbcTemplate.queryForObject("""
                    select exists (
                        select 1 from facilities
                         where tenant_id = ? and id = ? and status = 'ACTIVE'
                    )
                    """, Boolean.class, invitation.tenantId(), invitation.facilityId());
            if (!Boolean.TRUE.equals(activeFacility)) {
                return AcceptanceResult.INVALID;
            }
        }

        UUID userId = resolveOrCreateUser(identity);
        UUID membershipId = resolveOrCreateMembership(invitation.tenantId(), userId);

        if (invitation.facilityId() != null) {
            jdbcTemplate.update("""
                    insert into facility_memberships (tenant_id, facility_id, membership_id)
                    values (?, ?, ?)
                    on conflict (tenant_id, facility_id, membership_id) do nothing
                    """, invitation.tenantId(), invitation.facilityId(), membershipId);
        } else if ("ORGANIZATION".equals(roleScope)) {
            // Organization-wide administrators must be facility members wherever
            // their organization-wide permissions are expected to apply.
            jdbcTemplate.update("""
                    insert into facility_memberships (tenant_id, facility_id, membership_id)
                    select tenant_id, id, ?
                      from facilities
                     where tenant_id = ? and status = 'ACTIVE'
                    on conflict (tenant_id, facility_id, membership_id) do nothing
                    """, membershipId, invitation.tenantId());
        }

        jdbcTemplate.update("""
                insert into membership_role_assignments (
                    tenant_id, membership_id, role_id, facility_id
                ) values (?, ?, ?, ?)
                on conflict do nothing
                """, invitation.tenantId(), membershipId, invitation.roleId(), invitation.facilityId());

        int accepted = jdbcTemplate.update("""
                update tenant_invitations
                   set status = 'ACCEPTED',
                       accepted_at = now(),
                       accepted_by_user_id = ?
                 where id = ?
                   and tenant_id = ?
                   and status = 'PENDING'
                """, userId, invitation.id(), invitation.tenantId());
        if (accepted != 1) {
            throw new IllegalStateException("Invitation state changed during acceptance");
        }

        jdbcTemplate.update("""
                update invitation_delivery_outbox
                   set status = 'CANCELLED',
                       payload_ciphertext = ''::bytea,
                       payload_erased_at = now(),
                       lease_owner = null,
                       lease_expires_at = null,
                       updated_at = now()
                 where tenant_id = ?
                   and invitation_id = ?
                   and status in ('PENDING', 'RETRY', 'PROCESSING')
                   and (status <> 'PROCESSING' or lease_owner is not null)
                """, invitation.tenantId(), invitation.id());

        auditEventService.record(
                "membership.invitation.accepted",
                "tenant_invitation",
                invitation.id().toString(),
                AuditEventService.Outcome.SUCCESS,
                null,
                null,
                invitation.facilityId(),
                java.util.Map.of("invitation_status", "ACCEPTED", "role_id", invitation.roleId().toString()));

        return AcceptanceResult.ACCEPTED;
    }

    private UUID resolveOrCreateUser(VerifiedIdentity identity) {
        List<UUID> userIds = jdbcTemplate.query("""
                insert into app_users (
                    identity_issuer, identity_subject, email, display_name
                ) values (?, ?, ?, ?)
                on conflict (identity_issuer, identity_subject)
                do update set email = excluded.email, updated_at = now()
                    where app_users.status = 'ACTIVE'
                returning id
                """, (rs, rowNum) -> rs.getObject("id", UUID.class),
                identity.issuer(), identity.subject(), identity.email(), identity.displayName());

        if (userIds.size() != 1) {
            throw new IllegalStateException("The authenticated account is not eligible to join this organization");
        }
        return userIds.getFirst();
    }

    private UUID resolveOrCreateMembership(UUID tenantId, UUID userId) {
        jdbcTemplate.update("""
                insert into tenant_memberships (tenant_id, user_id, membership_status)
                values (?, ?, 'ACTIVE')
                on conflict (tenant_id, user_id) do nothing
                """, tenantId, userId);

        List<Membership> memberships = jdbcTemplate.query("""
                select id, membership_status
                  from tenant_memberships
                 where tenant_id = ? and user_id = ?
                 for update
                """, (rs, rowNum) -> new Membership(
                    rs.getObject("id", UUID.class), rs.getString("membership_status")),
                tenantId, userId);

        if (memberships.size() != 1) {
            throw new IllegalStateException("Could not establish organization membership");
        }

        Membership membership = memberships.getFirst();
        if ("INVITED".equals(membership.status())) {
            jdbcTemplate.update("""
                    update tenant_memberships
                       set membership_status = 'ACTIVE'
                     where tenant_id = ? and id = ? and membership_status = 'INVITED'
                    """, tenantId, membership.id());
        } else if (!"ACTIVE".equals(membership.status())) {
            throw new IllegalStateException("Suspended or revoked memberships cannot be reactivated by invitation");
        }
        return membership.id();
    }

    private VerifiedIdentity verifiedIdentity(Jwt jwt) {
        if (jwt == null
                || !Boolean.TRUE.equals(jwt.getClaims().get("email_verified"))
                || !StringUtils.hasText(jwt.getIssuer() == null ? null : jwt.getIssuer().toString())
                || !StringUtils.hasText(jwt.getSubject())) {
            return null;
        }
        String email = jwt.getClaimAsString("email");
        if (!StringUtils.hasText(email)) {
            return null;
        }
        String normalizedEmail = normalizeEmail(email);
        if (normalizedEmail == null) {
            return null;
        }
        String displayName = jwt.getClaimAsString("name");
        return new VerifiedIdentity(jwt.getIssuer().toString(), jwt.getSubject(),
                normalizedEmail, displayName);
    }

    private String normalizeEmail(String email) {
        if (!StringUtils.hasText(email) || email.length() > 320) {
            return null;
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        return normalized.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$") ? normalized : null;
    }

    public record AcceptanceOutcome(AcceptanceResult result, UUID tenantId) {\n    }\n\n    public enum AcceptanceResult {
        ACCEPTED,
        EXPIRED,
        INVALID,
        RATE_LIMITED
    }

    private record Capability(UUID invitationId, UUID tenantId) {
    }

    private record Invitation(
            UUID id,
            UUID tenantId,
            String invitedEmail,
            String status,
            Instant expiresAt,
            UUID roleId,
            UUID facilityId) {
    }

    private record Membership(UUID id, String status) {
    }

    private record VerifiedIdentity(String issuer, String subject, String email, String displayName) {
    }
}
