package rw.medhub.platform.invitation;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tenant-scoped transactional outbox persistence and lease state machine.
 * Provider I/O deliberately remains outside database transactions.
 */
@Service
public class InvitationDeliveryOutbox {

    private static final Duration MAX_RETRY_DELAY = Duration.ofHours(6);
    private final JdbcTemplate jdbcTemplate;
    private final InvitationDeliveryCipher cipher;

    public InvitationDeliveryOutbox(JdbcTemplate jdbcTemplate, InvitationDeliveryCipher cipher) {
        this.jdbcTemplate = jdbcTemplate;
        this.cipher = cipher;
    }

    public UUID enqueue(UUID tenantId, UUID invitationId, String recipientEmail, String rawToken) {
        UUID outboxId = UUID.randomUUID();
        String associatedData = associatedData(tenantId, outboxId, invitationId);
        InvitationDeliveryCipher.EncryptedPayload encrypted = cipher.encrypt(rawToken, associatedData);

        jdbcTemplate.update("""
                insert into invitation_delivery_outbox (
                    id, tenant_id, invitation_id, event_type, recipient_email,
                    payload_ciphertext, encryption_key_version, idempotency_key,
                    next_attempt_at
                ) values (?, ?, ?, 'INVITATION_CREATED', ?, ?, ?, ?, now())
                """,
                outboxId, tenantId, invitationId, recipientEmail,
                encrypted.ciphertext(), encrypted.keyVersion(),
                "invitation-created:" + invitationId);

        return outboxId;
    }

    /**
     * Claims due jobs for one tenant. The caller must obtain tenant IDs from a
     * trusted control-plane enumerator and establish TenantContext before use.
     * SKIP LOCKED allows multiple workers to claim disjoint batches safely.
     */
    @Transactional
    public List<DeliveryJob> claimBatch(UUID tenantId, String workerId, int batchSize, Duration leaseDuration) {
        requireTenant(tenantId);
        if (workerId == null || workerId.isBlank() || workerId.length() > 120) {
            throw new IllegalArgumentException("A valid worker ID is required");
        }
        if (batchSize < 1 || batchSize > 100) {
            throw new IllegalArgumentException("Batch size must be between 1 and 100");
        }
        if (leaseDuration == null || leaseDuration.compareTo(Duration.ofSeconds(10)) < 0
                || leaseDuration.compareTo(Duration.ofMinutes(15)) > 0) {
            throw new IllegalArgumentException("Lease duration must be between 10 seconds and 15 minutes");
        }

        // A crashed worker may leave an exhausted job leased forever. Retire it
        // and erase its secret before selecting new work.
        jdbcTemplate.update("""
                update invitation_delivery_outbox
                   set status = 'DEAD_LETTER',
                       payload_ciphertext = ''::bytea,
                       payload_erased_at = now(),
                       lease_owner = null,
                       lease_expires_at = null,
                       last_error_code = coalesce(last_error_code, 'LEASE_EXHAUSTED'),
                       updated_at = now()
                 where tenant_id = ?
                   and status = 'PROCESSING'
                   and lease_expires_at <= now()
                   and attempt_count >= max_attempts
                """, tenantId);

        return jdbcTemplate.query("""
                with candidates as (
                    select outbox.id, invitation.expires_at
                      from invitation_delivery_outbox outbox
                      join tenant_invitations invitation
                        on invitation.tenant_id = outbox.tenant_id
                       and invitation.id = outbox.invitation_id
                     where outbox.tenant_id = ?
                       and invitation.status = 'PENDING'
                       and invitation.expires_at > now()
                       and outbox.attempt_count < outbox.max_attempts
                       and (
                           (outbox.status in ('PENDING', 'RETRY') and outbox.next_attempt_at <= now())
                           or
                           (outbox.status = 'PROCESSING' and outbox.lease_expires_at <= now())
                       )
                     order by outbox.next_attempt_at, outbox.created_at
                     for update of outbox skip locked
                     limit ?
                )
                update invitation_delivery_outbox outbox
                   set status = 'PROCESSING',
                       attempt_count = outbox.attempt_count + 1,
                       lease_owner = ?,
                       lease_expires_at = now() + (? * interval '1 second'),
                       updated_at = now()
                  from candidates
                 where outbox.id = candidates.id
                returning outbox.id, outbox.invitation_id, outbox.recipient_email,
                          outbox.payload_ciphertext, outbox.encryption_key_version,
                          outbox.attempt_count, outbox.lease_expires_at,
                          candidates.expires_at, outbox.idempotency_key
                """, (rs, rowNum) -> new DeliveryJob(
                    rs.getObject("id", UUID.class),
                    rs.getObject("invitation_id", UUID.class),
                    rs.getString("recipient_email"),
                    rs.getBytes("payload_ciphertext"),
                    rs.getString("encryption_key_version"),
                    rs.getInt("attempt_count"),
                    rs.getTimestamp("lease_expires_at").toInstant(),
                    rs.getTimestamp("expires_at").toInstant(),
                    rs.getString("idempotency_key")),
                tenantId, batchSize, workerId, leaseDuration.toSeconds());
    }

    /**
     * Marks delivery complete and erases the encrypted token in the same
     * transaction. If the invitation was accepted/revoked/expired meanwhile,
     * the job is cancelled and erased instead of being marked delivered.
     */
    @Transactional
    public boolean markDelivered(UUID tenantId, UUID outboxId, String workerId) {
        requireTenant(tenantId);
        int updated = jdbcTemplate.update("""
                update invitation_delivery_outbox outbox
                   set status = 'DELIVERED',
                       delivered_at = now(),
                       payload_ciphertext = ''::bytea,
                       payload_erased_at = now(),
                       lease_owner = null,
                       lease_expires_at = null,
                       updated_at = now()
                 where outbox.tenant_id = ?
                   and outbox.id = ?
                   and outbox.status = 'PROCESSING'
                   and outbox.lease_owner = ?
                   and exists (
                       select 1 from tenant_invitations invitation
                        where invitation.tenant_id = outbox.tenant_id
                          and invitation.id = outbox.invitation_id
                          and invitation.status = 'PENDING'
                          and invitation.expires_at > now()
                   )
                """, tenantId, outboxId, workerId);
        if (updated == 1) {
            return true;
        }

        jdbcTemplate.update("""
                update invitation_delivery_outbox
                   set status = 'CANCELLED',
                       payload_ciphertext = ''::bytea,
                       payload_erased_at = now(),
                       lease_owner = null,
                       lease_expires_at = null,
                       updated_at = now()
                 where tenant_id = ? and id = ?
                   and status = 'PROCESSING' and lease_owner = ?
                """, tenantId, outboxId, workerId);
        return false;
    }

    /**
     * Applies bounded exponential backoff. Error codes are allow-listed and
     * truncated; exception messages and provider responses are never persisted.
     */
    @Transactional
    public boolean markFailed(UUID tenantId, UUID outboxId, String workerId, String errorCode) {
        requireTenant(tenantId);
        String safeCode = sanitizeErrorCode(errorCode);
        List<Integer> attempts = jdbcTemplate.query("""
                select attempt_count from invitation_delivery_outbox
                 where tenant_id = ? and id = ?
                   and status = 'PROCESSING' and lease_owner = ?
                 for update
                """, (rs, rowNum) -> rs.getInt(1), tenantId, outboxId, workerId);
        if (attempts.size() != 1) {
            return false;
        }

        int attempt = attempts.getFirst();
        Duration delay = retryDelay(attempt);
        int updated = jdbcTemplate.update("""
                update invitation_delivery_outbox
                   set status = case when attempt_count >= max_attempts
                                     then 'DEAD_LETTER' else 'RETRY' end,
                       next_attempt_at = case when attempt_count >= max_attempts
                                              then next_attempt_at
                                              else now() + (? * interval '1 second') end,
                       payload_ciphertext = case when attempt_count >= max_attempts
                                                 then ''::bytea else payload_ciphertext end,
                       payload_erased_at = case when attempt_count >= max_attempts
                                                 then now() else payload_erased_at end,
                       lease_owner = null,
                       lease_expires_at = null,
                       last_error_code = ?,
                       updated_at = now()
                 where tenant_id = ? and id = ?
                   and status = 'PROCESSING' and lease_owner = ?
                """, delay.toSeconds(), safeCode, tenantId, outboxId, workerId);
        return updated == 1;
    }

    /** Expires invitations and erases every undelivered secret for this tenant. */
    @Transactional
    public int cleanupExpired(UUID tenantId) {
        requireTenant(tenantId);
        jdbcTemplate.update("""
                update tenant_invitations
                   set status = 'EXPIRED'
                 where tenant_id = ? and status = 'PENDING' and expires_at <= now()
                """, tenantId);
        return jdbcTemplate.update("""
                update invitation_delivery_outbox outbox
                   set status = 'CANCELLED',
                       payload_ciphertext = ''::bytea,
                       payload_erased_at = now(),
                       lease_owner = null,
                       lease_expires_at = null,
                       updated_at = now()
                  from tenant_invitations invitation
                 where invitation.tenant_id = outbox.tenant_id
                   and invitation.id = outbox.invitation_id
                   and outbox.tenant_id = ?
                   and invitation.status = 'EXPIRED'
                   and outbox.status in ('PENDING', 'RETRY', 'PROCESSING')
                """, tenantId);
    }

    String decryptToken(UUID tenantId, UUID outboxId, UUID invitationId,
            byte[] ciphertext, String keyVersion) {
        return cipher.decrypt(ciphertext, associatedData(tenantId, outboxId, invitationId), keyVersion);
    }

    private Duration retryDelay(int attempt) {
        long seconds = Math.min(21_600L, 30L * (1L << Math.min(Math.max(attempt - 1, 0), 10)));
        return Duration.ofSeconds(seconds);
    }

    private String sanitizeErrorCode(String errorCode) {
        if (errorCode == null || errorCode.isBlank()) {
            return "DELIVERY_FAILED";
        }
        String sanitized = errorCode.toUpperCase(java.util.Locale.ROOT)
                .replaceAll("[^A-Z0-9_:-]", "_");
        return sanitized.substring(0, Math.min(sanitized.length(), 120));
    }

    private void requireTenant(UUID tenantId) {
        if (tenantId == null || !tenantId.equals(TenantContext.getTenantId())) {
            throw new IllegalStateException("Matching tenant context is required for outbox operations");
        }
    }

    private String associatedData(UUID tenantId, UUID outboxId, UUID invitationId) {
        return "medhub:invitation-delivery:v1:" + tenantId + ":" + outboxId + ":" + invitationId;
    }

    public record DeliveryJob(
            UUID id,
            UUID invitationId,
            String recipientEmail,
            byte[] encryptedPayload,
            String encryptionKeyVersion,
            int attemptCount,
            Instant leaseExpiresAt,
            Instant invitationExpiresAt,
            String idempotencyKey) {
    }
}
