package rw.medhub.platform.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class MedHubAuthorizationIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private MedHubAuthorization authorization;

    @AfterEach
    void clearContexts() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void facilityRoleAuthorizesOnlyItsFacilityAndPermission() {
        UUID tenantId = UUID.randomUUID();
        UUID facilityId = UUID.randomUUID();
        UUID otherFacilityId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        String issuer = "https://identity.example.test";
        String subject = "authorization-user-" + UUID.randomUUID();
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);

        try {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("""
                        insert into organizations (id, legal_name, display_name, status)
                        values (?, 'Authorization test tenant', 'Authorization tenant', 'ACTIVE')
                        """, tenantId);
                jdbcTemplate.update("""
                        insert into facilities (id, tenant_id, code, name, facility_type)
                        values (?, ?, 'AUTH-ONE', 'Authorization facility', 'CLINIC')
                        """, facilityId, tenantId);
                jdbcTemplate.update("""
                        insert into facilities (id, tenant_id, code, name, facility_type)
                        values (?, ?, 'AUTH-TWO', 'Other facility', 'CLINIC')
                        """, otherFacilityId, tenantId);
                jdbcTemplate.update("""
                        insert into app_users (id, identity_issuer, identity_subject, status)
                        values (?, ?, ?, 'ACTIVE')
                        """, userId, issuer, subject);
                jdbcTemplate.update("""
                        insert into tenant_memberships (tenant_id, user_id, membership_status)
                        values (?, ?, 'ACTIVE')
                        """, tenantId, userId);
                UUID membershipId = jdbcTemplate.queryForObject("""
                        select id from tenant_memberships where tenant_id = ? and user_id = ?
                        """, UUID.class, tenantId, userId);
                jdbcTemplate.update("""
                        insert into facility_memberships (tenant_id, facility_id, membership_id)
                        values (?, ?, ?)
                        """, tenantId, facilityId, membershipId);
                jdbcTemplate.update("""
                        insert into tenant_roles (tenant_id, id, role_key, display_name, scope)
                        values (?, ?, 'FACILITY_CLINICIAN', 'Facility Clinician', 'FACILITY')
                        """, tenantId, roleId);
                jdbcTemplate.update("""
                        insert into tenant_role_permissions (tenant_id, role_id, permission_key)
                        values (?, ?, 'patient.read')
                        """, tenantId, roleId);
                jdbcTemplate.update("""
                        insert into membership_role_assignments (tenant_id, membership_id, role_id, facility_id)
                        values (?, ?, ?, ?)
                        """, tenantId, membershipId, roleId, facilityId);
            });

            Jwt jwt = Jwt.withTokenValue("synthetic-test-token")
                    .header("alg", "none")
                    .issuer(issuer)
                    .subject(subject)
                    .build();
            SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

            assertTrue(authorization.hasPermission(facilityId, "patient.read"));
            assertFalse(authorization.hasPermission(otherFacilityId, "patient.read"));
            assertFalse(authorization.hasPermission(null, "patient.read"));
            assertFalse(authorization.hasPermission(facilityId, "patient.merge"));

            UUID membershipId = transactions.execute(status -> jdbcTemplate.queryForObject("""
                    select id from tenant_memberships where tenant_id = ? and user_id = ?
                    """, UUID.class, tenantId, userId));
            assertThrows(DataAccessException.class, () ->
                    transactions.executeWithoutResult(status -> jdbcTemplate.update("""
                            insert into membership_role_assignments
                                (tenant_id, membership_id, role_id, facility_id)
                            values (?, ?, ?, ?)
                            """, tenantId, membershipId, roleId, otherFacilityId)));
        } finally {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("delete from membership_role_assignments where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_role_permissions where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_roles where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from facility_memberships where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_memberships where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from facilities where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from organizations where id = ?", tenantId);
                jdbcTemplate.update("delete from app_users where id = ?", userId);
            });
        }
    }
}
