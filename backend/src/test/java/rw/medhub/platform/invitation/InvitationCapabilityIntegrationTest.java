package rw.medhub.platform.invitation;

import java.util.List;
import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
class InvitationCapabilityIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private InvitationTokenService tokenService;

    @Test
    void tokenResolverReturnsOnlyCapabilityAndRuntimeCannotReadPrivateIndex() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        UUID membershipId = UUID.randomUUID();
        String issuer = "https://identity.example.test";
        String subject = "inviter-" + UUID.randomUUID();
        String rawToken = tokenService.generateToken();
        String tokenHash = tokenService.hashToken(rawToken);
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        UUID invitationId;

        try {
            TenantContext.setTenantId(tenantId);
            invitationId = transactions.execute(status -> {
                jdbcTemplate.update("""
                        insert into organizations (id, legal_name, display_name, status)
                        values (?, 'Capability test tenant', 'Capability tenant', 'ACTIVE')
                        """, tenantId);
                jdbcTemplate.update("""
                        insert into app_users (id, identity_issuer, identity_subject, status)
                        values (?, ?, ?, 'ACTIVE')
                        """, userId, issuer, subject);
                jdbcTemplate.update("""
                        insert into tenant_memberships (id, tenant_id, user_id, membership_status)
                        values (?, ?, ?, 'ACTIVE')
                        """, membershipId, tenantId, userId);
                jdbcTemplate.update("""
                        insert into tenant_roles (id, tenant_id, role_key, display_name, scope)
                        values (?, ?, 'capability_test', 'Capability test', 'ORGANIZATION')
                        """, roleId, tenantId);
                return jdbcTemplate.queryForObject("""
                        insert into tenant_invitations (
                            tenant_id, invited_email, token_hash, invited_by_membership_id,
                            invited_role_id, expires_at
                        ) values (?, 'invitee@example.test', ?, ?, ?, now() + interval '1 hour')
                        returning id
                        """, UUID.class, tenantId, tokenHash, membershipId, roleId);
            });

            TenantContext.clear();
            List<Capability> resolved = jdbcTemplate.query("""
                    select invitation_id, tenant_id
                      from medhub_resolve_invitation_capability(?)
                    """, (rs, rowNum) -> new Capability(
                        rs.getObject("invitation_id", UUID.class),
                        rs.getObject("tenant_id", UUID.class)), tokenHash);

            assertEquals(1, resolved.size());
            assertEquals(invitationId, resolved.getFirst().invitationId());
            assertEquals(tenantId, resolved.getFirst().tenantId());

            assertThrows(DataAccessException.class, () ->
                    jdbcTemplate.queryForList("select * from medhub_invitation_capabilities"));
        } finally {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("delete from tenant_invitations where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_memberships where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_roles where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from organizations where id = ?", tenantId);
                jdbcTemplate.update("delete from app_users where id = ?", userId);
            });
            TenantContext.clear();
        }
    }

    private record Capability(UUID invitationId, UUID tenantId) {
    }
}
