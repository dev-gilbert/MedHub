package rw.medhub.platform.invitation;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tenant-scoped invitation lifecycle. The raw token is returned only to the
 * trusted delivery boundary; callers must never persist or log it.
 */
@Service
public class InvitationService {

    private static final Duration DEFAULT_LIFETIME = Duration.ofHours(72);

    private final JdbcTemplate jdbcTemplate;
    private final InvitationTokenService tokenService;
    private final MedHubAuthorization authorization;
    private final AuditEventService auditEventService;

    public InvitationService(
            JdbcTemplate jdbcTemplate,
            InvitationTokenService tokenService,
            MedHubAuthorization authorization,
            AuditEventService auditEventService) {
        this.jdbcTemplate = jdbcTemplate;
        this.tokenService = tokenService;
        this.authorization = authorization;
        this.auditEventService = auditEventService;
    }

    @Transactional
    public IssuedInvitation create(String invitedEmail) {
        UUID tenantId = requireTenant();
        if (!authorization.hasPermission(null, "membership.invite")) {
            throw new SecurityException("membership.invite permission is required");
        }

        String normalizedEmail = normalizeEmail(invitedEmail);
        String token = tokenService.generateToken();
        String tokenHash = tokenService.hashToken(token);
        Instant expiresAt = Instant.now().plus(DEFAULT_LIFETIME);
        UUID inviterMembershipId = currentMembershipId(tenantId);

        UUID invitationId = jdbcTemplate.queryForObject("""
                insert into tenant_invitations (
                    tenant_id, invited_email, token_hash, invited_by_membership_id, expires_at
                ) values (?, ?, ?, ?, ?)
                returning id
                """, UUID.class, tenantId, normalizedEmail, tokenHash, inviterMembershipId, expiresAt);

        auditEventService.record(
                "membership.invitation.created",
                "tenant_invitation",
                invitationId.toString(),
                AuditEventService.Outcome.SUCCESS,
                null,
                null,
                null,
                Map.of("invitation_status", "PENDING"));

        return new IssuedInvitation(invitationId, normalizedEmail, token, expiresAt);
    }

    @Transactional
    public void revoke(UUID invitationId) {
        UUID tenantId = requireTenant();
        if (!authorization.hasPermission(null, "membership.manage")) {
            throw new SecurityException("membership.manage permission is required");
        }
        if (invitationId == null) {
            throw new IllegalArgumentException("Invitation ID is required");
        }

        int updated = jdbcTemplate.update("""
                update tenant_invitations
                   set status = 'REVOKED', revoked_at = now()
                 where tenant_id = ?
                   and id = ?
                   and status = 'PENDING'
                """, tenantId, invitationId);
        if (updated != 1) {
            throw new IllegalArgumentException("Pending invitation was not found");
        }

        auditEventService.record(
                "membership.invitation.revoked",
                "tenant_invitation",
                invitationId.toString(),
                AuditEventService.Outcome.SUCCESS,
                null,
                null,
                null,
                Map.of("invitation_status", "REVOKED"));
    }

    private UUID requireTenant() {
        UUID tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException("Tenant context is required");
        }
        return tenantId;
    }

    private UUID currentMembershipId(UUID tenantId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            throw new IllegalStateException("Authenticated OIDC principal is required");
        }
        var jwt = jwtAuthentication.getToken();
        String issuer = jwt.getIssuer() == null ? null : jwt.getIssuer().toString();
        String subject = jwt.getSubject();
        if (issuer == null || subject == null) {
            throw new IllegalStateException("OIDC issuer and subject are required");
        }
        return jdbcTemplate.queryForObject("""
                select membership.id
                from tenant_memberships membership
                join app_users app_user on app_user.id = membership.user_id
                where membership.tenant_id = ?
                  and membership.membership_status = 'ACTIVE'
                  and app_user.status = 'ACTIVE'
                  and app_user.identity_issuer = ?
                  and app_user.identity_subject = ?
                """, UUID.class, tenantId, issuer, subject);
    }

    private String normalizeEmail(String email) {
        if (email == null || email.isBlank() || email.length() > 320) {
            throw new IllegalArgumentException("A valid invitation email is required");
        }
        String normalized = email.trim().toLowerCase(java.util.Locale.ROOT);
        if (!normalized.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw new IllegalArgumentException("A valid invitation email is required");
        }
        return normalized;
    }

    public record IssuedInvitation(UUID id, String email, String rawToken, Instant expiresAt) {
    }
}
