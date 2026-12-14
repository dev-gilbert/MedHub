package rw.medhub.platform.invitation;

import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Persists delivery intent in the caller's transaction. This service does not
 * send email; a separately deployed worker/provider adapter will consume jobs.
 */
@Service
public class InvitationDeliveryOutbox {

    private final JdbcTemplate jdbcTemplate;
    private final InvitationDeliveryCipher cipher;

    public InvitationDeliveryOutbox(JdbcTemplate jdbcTemplate, InvitationDeliveryCipher cipher) {
        this.jdbcTemplate = jdbcTemplate;
        this.cipher = cipher;
    }

    public UUID enqueue(UUID tenantId, UUID invitationId, String recipientEmail,
            String rawToken, Instant expiresAt) {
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
     * Worker-only decryption boundary. The caller must already have established
     * tenant context and loaded this row through tenant-scoped access.
     */
    public String decryptToken(UUID tenantId, UUID outboxId, UUID invitationId,
            byte[] ciphertext, String keyVersion) {
        return cipher.decrypt(ciphertext, associatedData(tenantId, outboxId, invitationId), keyVersion);
    }

    private String associatedData(UUID tenantId, UUID outboxId, UUID invitationId) {
        return "medhub:invitation-delivery:v1:" + tenantId + ":" + outboxId + ":" + invitationId;
    }
}
