package rw.medhub.platform.tenant;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class TenantMembershipVerifierIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private TenantMembershipVerifier membershipVerifier;

    @Test
    void membershipMustBeActiveForExactIssuerSubjectAndTenant() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        String issuer = "https://identity.example.test";
        String subject = "synthetic-user-" + UUID.randomUUID();
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);

        try {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("""
                        insert into organizations (id, legal_name, display_name, status)
                        values (?, 'Membership test tenant', 'Membership tenant', 'ACTIVE')
                        """, tenantId);
                jdbcTemplate.update("""
                        insert into app_users (id, identity_issuer, identity_subject, status)
                        values (?, ?, ?, 'ACTIVE')
                        """, userId, issuer, subject);
                jdbcTemplate.update("""
                        insert into tenant_memberships (tenant_id, user_id, membership_status)
                        values (?, ?, 'ACTIVE')
                        """, tenantId, userId);
            });

            // Verify that the membership bootstrap query establishes its own tenant scope.
            TenantContext.clear();
            assertTrue(membershipVerifier.isActiveMember(tenantId, issuer, subject));
            assertFalse(membershipVerifier.isActiveMember(tenantId, issuer, "another-subject"));
            assertFalse(membershipVerifier.isActiveMember(UUID.randomUUID(), issuer, subject));

            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> jdbcTemplate.update("""
                    update tenant_memberships
                    set membership_status = 'SUSPENDED'
                    where tenant_id = ? and user_id = ?
                    """, tenantId, userId));
            TenantContext.clear();

            assertFalse(membershipVerifier.isActiveMember(tenantId, issuer, subject));
        } finally {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("delete from tenant_memberships where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from organizations where id = ?", tenantId);
                jdbcTemplate.update("delete from app_users where id = ?", userId);
            });
            TenantContext.clear();
        }
    }
}
