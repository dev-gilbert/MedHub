package rw.medhub.platform.invitation;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
 * Tenant-scoped invitation lifecycle. Raw tokens are encrypted into the
 * transactional outbox and are never returned to API callers.
 */
@Service
public class InvitationService {

    private static final Duration DEFAULT_LIFETIME = Duration.ofHours(72);

    private final JdbcTemplate jdbcTemplate;
    private final InvitationTokenService tokenService;
    private final MedHubAuthorization authorization;
    private final AuditEventService auditEventService;
    private final InvitationDeliveryOutbox deliveryOutbox;

    public InvitationService(
            JdbcTemplate jdbcTemplate,
            InvitationTokenService tokenService,
            MedHubAuthorization authorization,
            AuditEventService auditEventService,
            InvitationDeliveryOutbox deliveryOutbox) {
        this.jdbcTemplate = jdbcTemplate;
        this.tokenService = tokenService;
        this.authorization = authorization;
        this.auditEventService = auditEventService;
        this.deliveryOutbox = deliveryOutbox;
    }

    /**
     * Issues an invitation with an explicit, pre-approved tenant role and
     * optional facility scope. Custom roles are permission-ceiling checked;
     * predefined system roles require the matching scoped template-appointment authority.
     */
    @Transactional
    public IssuedInvitation create(String invitedEmail, UUID roleId, UUID facilityId) {
        UUID tenantId = requireTenant();
        String normalizedEmail = normalizeEmail(invitedEmail);
        if (roleId == null) {
            throw new IllegalArgumentException("An approved role is required for every invitation");
        }

        Map<String,Object> selectedRole = jdbcTemplate.queryForMap("""
                select scope,role_key,is_system_template
                  from tenant_roles
                 where tenant_id = ?
                   and id = ?
                   and is_active = true
                """, tenantId, roleId);
        String roleScope=String.valueOf(selectedRole.get("scope"));
        String roleKey=String.valueOf(selectedRole.get("role_key"));
        boolean systemTemplate=Boolean.TRUE.equals(selectedRole.get("is_system_template"));
        UUID authorizationFacilityId = "FACILITY".equals(roleScope) ? facilityId : null;
        if (!authorization.hasPermission(authorizationFacilityId, "membership.invite")
                || !authorization.hasPermission(authorizationFacilityId, "role.manage")) {
            throw new SecurityException("membership.invite and role.manage permissions are required for the invitation scope");
        }

        if ("ORGANIZATION".equals(roleScope) && facilityId != null) {
            throw new IllegalArgumentException("Organization-scoped roles cannot target a facility");
        }
        if ("FACILITY".equals(roleScope) && facilityId == null) {
            throw new IllegalArgumentException("Facility-scoped roles require a facility");
        }

        if (facilityId != null) {
            Boolean activeFacility = jdbcTemplate.queryForObject("""
                    select exists (
                        select 1 from facilities
                         where tenant_id = ? and id = ? and status = 'ACTIVE'
                    )
                    """, Boolean.class, tenantId, facilityId);
            if (!Boolean.TRUE.equals(activeFacility)) {
                throw new IllegalArgumentException("An active facility is required");
            }
        }

        List<String> grantedPermissions = jdbcTemplate.queryForList("""
                select permission_key
                  from tenant_role_permissions
                 where tenant_id = ? and role_id = ?
                """, String.class, tenantId, roleId);
        if (grantedPermissions.isEmpty()) {
            throw new IllegalArgumentException("An invitation role must grant at least one permission");
        }
        if (systemTemplate) {
            String appointmentPermission=templateAppointmentPermission(roleKey);
            if (appointmentPermission==null || !authorization.hasPermission(authorizationFacilityId,appointmentPermission)) {
                throw new SecurityException("Inviter is not authorized to appoint this system role template");
            }
        } else {
            for (String permission : grantedPermissions) {
                if (!authorization.hasPermission(facilityId, permission)) {
                    throw new SecurityException("Inviter is not authorized to grant the selected role");
                }
            }
        }

        String token = tokenService.generateToken();
        String tokenHash = tokenService.hashToken(token);
        Instant expiresAt = Instant.now().plus(DEFAULT_LIFETIME);
        UUID inviterMembershipId = currentMembershipId(tenantId);

        UUID invitationId = jdbcTemplate.queryForObject("""
                insert into tenant_invitations (
                    tenant_id, invited_email, token_hash, invited_by_membership_id,
                    invited_role_id, invited_facility_id, expires_at
                ) values (?, ?, ?, ?, ?, ?, ?)
                returning id
                """, UUID.class, tenantId, normalizedEmail, tokenHash, inviterMembershipId,
                roleId, facilityId, Timestamp.from(expiresAt));

        deliveryOutbox.enqueue(tenantId, invitationId, normalizedEmail, token);

        auditEventService.record(
                "membership.invitation.created",
                "tenant_invitation",
                invitationId.toString(),
                AuditEventService.Outcome.SUCCESS,
                null,
                null,
                facilityId,
                Map.of("invitation_status", "PENDING", "role_id", roleId.toString()));

        return new IssuedInvitation(invitationId, normalizedEmail, expiresAt);
    }

    @Transactional
    public void revoke(UUID invitationId) {
        UUID tenantId = requireTenant();
        if (invitationId == null) {
            throw new IllegalArgumentException("Invitation ID is required");
        }
        UUID facilityId = jdbcTemplate.queryForObject("""
                select invited_facility_id from tenant_invitations
                 where tenant_id = ? and id = ?
                """, UUID.class, tenantId, invitationId);
        if (!authorization.hasPermission(facilityId, "membership.manage")) {
            throw new SecurityException("membership.manage permission is required at the invitation scope");
        }

        int updated = jdbcTemplate.update("""
                update tenant_invitations
                   set status = 'REVOKED', revoked_at = now()
                 where tenant_id = ?
                   and id = ?
                   and invited_facility_id is not distinct from ?
                   and status = 'PENDING'
                """, tenantId, invitationId, facilityId);
        if (updated != 1) {
            throw new IllegalArgumentException("Pending invitation was not found");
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
                   and status in ('PENDING', 'RETRY', 'PROCESSING', 'DEAD_LETTER')
                   and (status <> 'PROCESSING' or lease_owner is not null)
                """, tenantId, invitationId);

        auditEventService.record(
                "membership.invitation.revoked",
                "tenant_invitation",
                invitationId.toString(),
                AuditEventService.Outcome.SUCCESS,
                null,
                null,
                facilityId,
                Map.of("invitation_status", "REVOKED"));
    }

    static String templateAppointmentPermission(String roleKey) {
        if(roleKey==null) return null;
        return switch(roleKey) {
            case "RECEPTIONIST","CASHIER","FACILITY_ADMIN" -> "role.assign.operational_templates";
            case "TRIAGE_NURSE","CLINICIAN" -> "role.assign.clinical_templates";
            case "CLINICAL_GOVERNANCE","FACILITY_ADMIN" -> "role.assign.governance";
            default -> null;
        };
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

    public record IssuedInvitation(UUID id, String email, Instant expiresAt) {
    }
}
