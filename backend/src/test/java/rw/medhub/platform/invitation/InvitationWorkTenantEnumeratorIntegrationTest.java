package rw.medhub.platform.invitation;

import java.util.UUID;

import javax.sql.DataSource;

import rw.medhub.platform.tenant.TenantContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class InvitationWorkTenantEnumeratorIntegrationTest {

    @Autowired
    private JdbcTemplate appJdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private InvitationDeliveryOutbox outbox;

    @Value("${spring.datasource.url}")
    private String databaseUrl;

    @Value("${medhub.worker.database-username:medhub_worker}")
    private String workerUsername;

    @Value("${medhub.worker.database-password:medhub_worker_local}")
    private String workerPassword;

    private JdbcTemplate workerJdbcTemplate;

    @BeforeEach
    void createWorkerJdbcTemplate() {
        DataSource workerDataSource = new DriverManagerDataSource(databaseUrl, workerUsername, workerPassword);
        workerJdbcTemplate = new JdbcTemplate(workerDataSource);
    }

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    @Test
    void onlyDedicatedWorkerCanEnumerateTenantIdsAndCannotReadClinicalOrOrganizationTables() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID membershipId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        String issuer = "https://worker-enumerator.example.test";
        String subject = "worker-" + UUID.randomUUID();
        String email = "worker-" + UUID.randomUUID() + "@example.test";
        String token = "synthetic-worker-enumerator-token-123456789";
        UUID[] invitationId = new UUID[1];

        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        try {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                appJdbcTemplate.update("""
                        insert into organizations (id, legal_name, display_name, status)
                        values (?, 'Worker test tenant', 'Worker tenant', 'ACTIVE')
                        """, tenantId);
                appJdbcTemplate.update("""
                        insert into app_users (id, identity_issuer, identity_subject, status)
                        values (?, ?, ?, 'ACTIVE')
                        """, userId, issuer, subject);
                appJdbcTemplate.update("""
                        insert into tenant_memberships (id, tenant_id, user_id, membership_status)
                        values (?, ?, ?, 'ACTIVE')
                        """, membershipId, tenantId, userId);
                appJdbcTemplate.update("""
                        insert into tenant_roles (id, tenant_id, role_key, display_name, scope)
                        values (?, ?, 'worker_test', 'Worker test role', 'ORGANIZATION')
                        """, roleId, tenantId);
                invitationId[0] = appJdbcTemplate.queryForObject("""
                        insert into tenant_invitations (
                            tenant_id, invited_email, token_hash, invited_by_membership_id,
                            invited_role_id, expires_at
                        ) values (?, ?, ?, ?, ?, now() + interval '1 hour')
                        returning id
                        """, UUID.class, tenantId, email,
                        new InvitationTokenService().hashToken(token), membershipId, roleId);
                outbox.enqueue(tenantId, invitationId[0], email, token);
            });

            var discoveredTenants = new InvitationWorkTenantEnumerator(workerJdbcTemplate)
                    .findTenantsWithWork(10);
            assertTrue(discoveredTenants.contains(tenantId),
                    "The dedicated worker must discover the tenant created by this test");
            assertEquals(1, discoveredTenants.stream().filter(tenantId::equals).count(),
                    "The worker must return each tenant only once");

            assertFalse(appJdbcTemplate.queryForObject("""
                    select has_function_privilege(
                        'medhub_app',
                        'medhub_list_invitation_work_tenants(integer)',
                        'EXECUTE'
                    )
                    """, Boolean.class));
            assertTrue(appJdbcTemplate.queryForObject("""
                    select has_function_privilege(
                        'medhub_worker',
                        'medhub_list_invitation_work_tenants(integer)',
                        'EXECUTE'
                    )
                    """, Boolean.class));
            assertFalse(workerJdbcTemplate.queryForObject(
                    "select has_table_privilege('medhub_worker', 'facilities', 'SELECT')",
                    Boolean.class));
            assertFalse(workerJdbcTemplate.queryForObject(
                    "select has_table_privilege('medhub_worker', 'organizations', 'SELECT')",
                    Boolean.class));

            assertThrows(org.springframework.dao.DataAccessException.class,
                    () -> appJdbcTemplate.queryForList(
                            "select * from medhub_list_invitation_work_tenants(10)"));
            assertThrows(IllegalArgumentException.class,
                    () -> new InvitationWorkTenantEnumerator(workerJdbcTemplate).findTenantsWithWork(101));
        } finally {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                appJdbcTemplate.update(
                        "delete from invitation_delivery_outbox where tenant_id = ?", tenantId);
                appJdbcTemplate.update(
                        "delete from tenant_invitations where tenant_id = ?", tenantId);
                appJdbcTemplate.update(
                        "delete from tenant_memberships where tenant_id = ?", tenantId);
                appJdbcTemplate.update(
                        "delete from tenant_roles where tenant_id = ?", tenantId);
                appJdbcTemplate.update(
                        "delete from organizations where id = ?", tenantId);
                appJdbcTemplate.update(
                        "delete from app_users where identity_issuer = ? and identity_subject = ?",
                        issuer, subject);
            });
            TenantContext.clear();
        }
    }
}
