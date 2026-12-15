package rw.medhub.platform.invitation;

import java.util.List;
import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Polls the trusted work index from the isolated worker runtime.
 *
 * The worker role obtains tenant IDs only from the restricted database
 * function. Each tenant is processed with an explicit, short-lived
 * TenantContext. No public request or queue payload can select a tenant.
 */
@Component
@Profile("worker")
@ConditionalOnExpression(
        "${medhub.invitation.worker.scheduler-enabled:false} and "
        + "${medhub.invitation.delivery.enabled:false}")
public class InvitationDeliveryWorkerScheduler {

    private static final Logger log = LoggerFactory.getLogger(InvitationDeliveryWorkerScheduler.class);

    private final InvitationWorkTenantEnumerator tenantEnumerator;
    private final InvitationDeliveryDispatcher dispatcher;
    private final InvitationDeliveryOutbox outbox;
    private final InvitationDeliveryOperationsService operations;
    private final String workerId;
    private final int tenantBatchSize;
    private final int deliveryBatchSize;

    public InvitationDeliveryWorkerScheduler(
            InvitationWorkTenantEnumerator tenantEnumerator,
            InvitationDeliveryDispatcher dispatcher,
            InvitationDeliveryOutbox outbox,
            InvitationDeliveryOperationsService operations,
            @Value("${medhub.invitation.worker.worker-id:medhub-invitation-worker}") String workerId,
            @Value("${medhub.invitation.worker.tenant-batch-size:50}") int tenantBatchSize,
            @Value("${medhub.invitation.worker.delivery-batch-size:25}") int deliveryBatchSize) {
        if (workerId == null || workerId.isBlank() || workerId.length() > 120) {
            throw new IllegalArgumentException("A valid worker ID is required");
        }
        if (tenantBatchSize < 1 || tenantBatchSize > 100) {
            throw new IllegalArgumentException("Tenant batch size must be between 1 and 100");
        }
        if (deliveryBatchSize < 1 || deliveryBatchSize > 100) {
            throw new IllegalArgumentException("Delivery batch size must be between 1 and 100");
        }
        this.tenantEnumerator = tenantEnumerator;
        this.dispatcher = dispatcher;
        this.outbox = outbox;
        this.operations = operations;
        this.workerId = workerId;
        this.tenantBatchSize = tenantBatchSize;
        this.deliveryBatchSize = deliveryBatchSize;
    }

    @Scheduled(
            fixedDelayString = "${medhub.invitation.worker.poll-interval-ms:5000}",
            initialDelayString = "${medhub.invitation.worker.initial-delay-ms:10000}")
    public void poll() {
        pollOnce();
    }

    /** Public for deterministic scheduler tests; production calls this via @Scheduled. */
    public int pollOnce() {
        List<UUID> tenantIds = tenantEnumerator.findTenantsWithWork(tenantBatchSize);
        int delivered = 0;

        for (UUID tenantId : tenantIds) {
            try {
                int tenantDelivered = dispatcher.dispatchTenantBatch(
                        tenantId, workerId, deliveryBatchSize);
                delivered += tenantDelivered;
                TenantContext.setTenantId(tenantId);
                try {
                    operations.heartbeat(workerId, true, null);
                } finally {
                    TenantContext.clear();
                }
                TenantContext.setTenantId(tenantId);
                try {
                    outbox.cleanupExpired(tenantId);
                } finally {
                    TenantContext.clear();
                }
            } catch (RuntimeException exception) {
                // Never log exception messages, recipient addresses, tokens or
                // provider response bodies. Continue with other tenants.
                log.warn("Invitation worker tenant batch failed; tenantId={}, failureType={}",
                        tenantId, exception.getClass().getSimpleName());
                TenantContext.setTenantId(tenantId);
                try {
                    operations.heartbeat(workerId, false, "WORKER_POLL_FAILED");
                } catch (RuntimeException heartbeatFailure) {
                    log.warn("Invitation worker heartbeat update failed; tenantId={}, failureType={}",
                            tenantId, heartbeatFailure.getClass().getSimpleName());
                } finally {
                    TenantContext.clear();
                }
            }
        }
        return delivered;
    }
}
