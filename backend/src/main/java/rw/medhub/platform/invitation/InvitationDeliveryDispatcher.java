package rw.medhub.platform.invitation;

import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Dispatches claimed jobs without holding database transactions during
 * provider I/O. This bean is enabled only when a sender adapter is installed.
 */
@Service
@Profile("worker")
@ConditionalOnProperty(name = "medhub.invitation.delivery.enabled", havingValue = "true")
public class InvitationDeliveryDispatcher {

    private static final Duration DEFAULT_LEASE = Duration.ofMinutes(2);

    private final InvitationDeliveryOutbox outbox;
    private final InvitationDeliverySender sender;

    public InvitationDeliveryDispatcher(
            InvitationDeliveryOutbox outbox,
            InvitationDeliverySender sender) {
        this.outbox = outbox;
        this.sender = sender;
    }

    /**
     * Dispatches one bounded tenant batch. The caller must supply a tenant ID
     * from a trusted control-plane enumerator, never from a public request.
     */
    public int dispatchTenantBatch(UUID tenantId, String workerId, int batchSize) {
        TenantContext.setTenantId(tenantId);
        try {
            var jobs = outbox.claimBatch(tenantId, workerId, batchSize, DEFAULT_LEASE);
            int delivered = 0;
            for (var job : jobs) {
                try {
                    String token = outbox.decryptToken(
                            tenantId, job.id(), job.invitationId(),
                            job.encryptedPayload(), job.encryptionKeyVersion());
                    sender.send(new InvitationDeliverySender.InvitationDeliveryMessage(
                            job.invitationId(), job.recipientEmail(), token,
                            job.invitationExpiresAt(), job.idempotencyKey()));
                    if (outbox.markDelivered(tenantId, job.id(), workerId)) {
                        delivered++;
                    }
                } catch (RuntimeException exception) {
                    // Persist a stable code only. Never persist exception text,
                    // provider response bodies, token values or message URLs.
                    outbox.markFailed(tenantId, job.id(), workerId, "DELIVERY_ATTEMPT_FAILED");
                }
            }
            return delivered;
        } finally {
            TenantContext.clear();
        }
    }
}
