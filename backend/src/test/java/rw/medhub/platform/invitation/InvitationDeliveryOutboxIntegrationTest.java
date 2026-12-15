package rw.medhub.platform.invitation;

import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class InvitationDeliveryOutboxIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private InvitationDeliveryOutbox outbox;

    @Test
    void persistsOnlyEncryptedDeliveryTokenInsideTenantScope() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID membershipId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        String issuer = "https://outbox.example.test";
        String subject = "outbox-" + UUID.randomUUID();
        String email = "outbox-" + UUID.randomUUID() + "@example.test";
        String deadLetterEmail = "dead-letter-" + UUID.randomUUID() + "@example.test";
        String token = "synthetic-outbox-token-value-123456789";
        String tokenHash = new InvitationTokenService().hashToken(token);
        UUID[] invitationId = new UUID[1];
        UUID[] outboxId = new UUID[1];
        UUID[] deadLetterInvitationId = new UUID[1];
        UUID[] deadLetterOutboxId = new UUID[1];
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);

        try {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("""
                        insert into organizations (id, legal_name, display_name, status)
                        values (?, 'Outbox test tenant', 'Outbox tenant', 'ACTIVE')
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
                        values (?, ?, 'outbox_test', 'Outbox test role', 'ORGANIZATION')
                        """, roleId, tenantId);
                invitationId[0] = jdbcTemplate.queryForObject("""
                        insert into tenant_invitations (
                            tenant_id, invited_email, token_hash, invited_by_membership_id,
                            invited_role_id, expires_at
                        ) values (?, ?, ?, ?, ?, now() + interval '1 hour')
                        returning id
                        """, UUID.class, tenantId, email, tokenHash, membershipId, roleId);

                outboxId[0] = outbox.enqueue(tenantId, invitationId[0], email, token);
            });

            transactions.executeWithoutResult(status -> {
                var row = jdbcTemplate.queryForMap("""
                        select payload_ciphertext, encryption_key_version, status
                          from invitation_delivery_outbox
                         where tenant_id = ? and id = ?
                        """, tenantId, outboxId[0]);
                byte[] ciphertext = (byte[]) row.get("payload_ciphertext");
                assertFalse(new String(ciphertext, java.nio.charset.StandardCharsets.UTF_8).contains(token));
                assertEquals("PENDING", row.get("status"));
                assertEquals(token, outbox.decryptToken(
                        tenantId, outboxId[0], invitationId[0], ciphertext,
                        (String) row.get("encryption_key_version")));
            });

            transactions.executeWithoutResult(status -> {
                var firstClaim = outbox.claimBatch(tenantId, "worker-a", 10, java.time.Duration.ofMinutes(2));
                assertEquals(1, firstClaim.size());
                assertEquals(1, firstClaim.getFirst().attemptCount());

                // Simulate a crashed worker: an expired lease can be reclaimed.
                jdbcTemplate.update("""
                        update invitation_delivery_outbox
                           set lease_expires_at = now() - interval '1 second'
                         where tenant_id = ? and id = ?
                        """, tenantId, outboxId[0]);
                var secondClaim = outbox.claimBatch(tenantId, "worker-b", 10, java.time.Duration.ofMinutes(2));
                assertEquals(1, secondClaim.size());
                assertEquals(2, secondClaim.getFirst().attemptCount());
                assertFalse(outbox.markFailed(tenantId, outboxId[0], "worker-a", "STALE_WORKER"));
                assertTrue(outbox.markFailed(tenantId, outboxId[0], "worker-b", "provider unavailable"));

                jdbcTemplate.update("""
                        update invitation_delivery_outbox
                           set next_attempt_at = now()
                         where tenant_id = ? and id = ?
                        """, tenantId, outboxId[0]);
                var thirdClaim = outbox.claimBatch(tenantId, "worker-c", 10, java.time.Duration.ofMinutes(2));
                assertEquals(1, thirdClaim.size());
                assertEquals(3, thirdClaim.getFirst().attemptCount());
                assertTrue(outbox.markDelivered(tenantId, outboxId[0], "worker-c"));

                var completed = jdbcTemplate.queryForMap("""
                        select status, octet_length(payload_ciphertext) as payload_size,
                               payload_erased_at, attempt_count
                          from invitation_delivery_outbox
                         where tenant_id = ? and id = ?
                        """, tenantId, outboxId[0]);
                assertEquals("DELIVERED", completed.get("status"));
                assertEquals(0, ((Number) completed.get("payload_size")).intValue());
                assertEquals(3, ((Number) completed.get("attempt_count")).intValue());
                org.junit.jupiter.api.Assertions.assertNotNull(completed.get("payload_erased_at"));

                String secondToken = "synthetic-dead-letter-token-123456789";
                deadLetterInvitationId[0] = jdbcTemplate.queryForObject("""
                        insert into tenant_invitations (
                            tenant_id, invited_email, token_hash, invited_by_membership_id,
                            invited_role_id, expires_at
                        ) values (?, ?, ?, ?, ?, now() + interval '1 hour')
                        returning id
                        """, UUID.class, tenantId, deadLetterEmail,
                        new InvitationTokenService().hashToken(secondToken), membershipId, roleId);
                deadLetterOutboxId[0] = outbox.enqueue(
                        tenantId, deadLetterInvitationId[0], deadLetterEmail, secondToken);
                jdbcTemplate.update("""
                        update invitation_delivery_outbox
                           set max_attempts = 1
                         where tenant_id = ? and id = ?
                        """, tenantId, deadLetterOutboxId[0]);

                var finalAttempt = outbox.claimBatch(
                        tenantId, "worker-dead", 10, java.time.Duration.ofMinutes(2));
                assertEquals(1, finalAttempt.size());
                assertTrue(outbox.markFailed(
                        tenantId, deadLetterOutboxId[0], "worker-dead", "PROVIDER_REJECTED"));
                var deadLetter = jdbcTemplate.queryForMap("""
                        select status, octet_length(payload_ciphertext) as payload_size
                          from invitation_delivery_outbox
                         where tenant_id = ? and id = ?
                        """, tenantId, deadLetterOutboxId[0]);
                assertEquals("DEAD_LETTER", deadLetter.get("status"));
                assertTrue(((Number) deadLetter.get("payload_size")).intValue() > 0);
                byte[] retainedCiphertext = (byte[]) jdbcTemplate.queryForObject(
                        "select payload_ciphertext from invitation_delivery_outbox where tenant_id = ? and id = ?",
                        byte[].class, tenantId, deadLetterOutboxId[0]);
                assertEquals(secondToken, outbox.decryptToken(tenantId, deadLetterOutboxId[0],
                        deadLetterInvitationId[0], retainedCiphertext,
                        jdbcTemplate.queryForObject("select encryption_key_version from invitation_delivery_outbox where tenant_id = ? and id = ?",
                                String.class, tenantId, deadLetterOutboxId[0])));
            });
        } finally {
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("delete from invitation_delivery_outbox where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_invitations where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_memberships where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_roles where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from organizations where id = ?", tenantId);
                jdbcTemplate.update("delete from app_users where identity_issuer = ? and identity_subject = ?",
                        issuer, subject);
            });
            TenantContext.clear();
        }
    }
}
