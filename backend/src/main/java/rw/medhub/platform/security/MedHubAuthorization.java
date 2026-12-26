package rw.medhub.platform.security;

import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database-backed authorization check. Invoke from backend use cases or
 * @PreAuthorize expressions; never use frontend state as an authorization source.
 */
@Component("medHubAuthorization")
public class MedHubAuthorization {

    private static final String ORGANIZATION_PERMISSION_SQL = """
            select exists (
                select 1
                from membership_role_assignments assignment
                join tenant_memberships membership
                  on membership.tenant_id = assignment.tenant_id
                 and membership.id = assignment.membership_id
                join app_users app_user on app_user.id = membership.user_id
                join tenant_roles role
                  on role.tenant_id = assignment.tenant_id
                 and role.id = assignment.role_id
                join tenant_role_permissions role_permission
                  on role_permission.tenant_id = role.tenant_id
                 and role_permission.role_id = role.id
                join organizations organization on organization.id = membership.tenant_id
                where assignment.tenant_id = ?
                  and assignment.facility_id is null
                  and assignment.revoked_at is null
                  and membership.membership_status = 'ACTIVE'
                  and app_user.status = 'ACTIVE'
                  and app_user.identity_issuer = ?
                  and app_user.identity_subject = ?
                  and role.is_active = true
                  and role_permission.permission_key = ?
                  and organization.status = 'ACTIVE'
            )
            """;

    private static final String FACILITY_PERMISSION_SQL = """
            select exists (
                select 1
                from membership_role_assignments assignment
                join tenant_memberships membership
                  on membership.tenant_id = assignment.tenant_id
                 and membership.id = assignment.membership_id
                join app_users app_user on app_user.id = membership.user_id
                join tenant_roles role
                  on role.tenant_id = assignment.tenant_id
                 and role.id = assignment.role_id
                join tenant_role_permissions role_permission
                  on role_permission.tenant_id = role.tenant_id
                 and role_permission.role_id = role.id
                join organizations organization on organization.id = membership.tenant_id
                where assignment.tenant_id = ?
                  and (assignment.facility_id is null or assignment.facility_id = ?)
                  and assignment.revoked_at is null
                  and membership.membership_status = 'ACTIVE'
                  and app_user.status = 'ACTIVE'
                  and app_user.identity_issuer = ?
                  and app_user.identity_subject = ?
                  and role.is_active = true
                  and role_permission.permission_key = ?
                  and organization.status = 'ACTIVE'
                  and exists (
                      select 1
                      from facility_memberships facility_membership
                      where facility_membership.tenant_id = assignment.tenant_id
                        and facility_membership.facility_id = ?
                        and facility_membership.membership_id = membership.id
                  )
                  and (
                      ? in ('facility.read', 'facility.manage', 'organization.read', 'role.read', 'membership.read', 'membership.manage')
                      or exists (
                          select 1 from facilities facility
                           where facility.tenant_id = assignment.tenant_id
                             and facility.id = ?
                             and facility.status = 'ACTIVE'
                      )
                  )
            )
            """;

    private final JdbcTemplate jdbcTemplate;

    public MedHubAuthorization(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Checks an organization permission when facilityId is null. For facility
     * resources, the user must have explicit facility membership and either an
     * organization-wide or matching facility-scoped assignment.
     */
    @Transactional(readOnly = true)
    public boolean hasPermission(UUID facilityId, String permissionKey) {
        UUID tenantId = TenantContext.getTenantId();
        if (tenantId == null || permissionKey == null || permissionKey.isBlank()) {
            return false;
        }

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            return false;
        }

        var jwt = jwtAuthentication.getToken();
        String issuer = jwt.getIssuer() == null ? null : jwt.getIssuer().toString();
        String subject = jwt.getSubject();
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
            return false;
        }

        Boolean allowed;
        if (facilityId == null) {
            allowed = jdbcTemplate.queryForObject(
                    ORGANIZATION_PERMISSION_SQL,
                    Boolean.class,
                    tenantId,
                    issuer,
                    subject,
                    permissionKey);
        } else {
            allowed = jdbcTemplate.queryForObject(
                    FACILITY_PERMISSION_SQL,
                    Boolean.class,
                    tenantId,
                    facilityId,
                    issuer,
                    subject,
                    permissionKey,
                    facilityId,
                    permissionKey,
                    facilityId);
        }
        return Boolean.TRUE.equals(allowed);
    }
}
