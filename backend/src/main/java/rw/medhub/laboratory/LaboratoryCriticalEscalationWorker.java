package rw.medhub.laboratory;

import java.util.List;
import java.util.UUID;
import rw.medhub.platform.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Isolated worker scheduler for facility-approved critical-result response windows. */
@Component
@Profile("worker")
@ConditionalOnProperty(name="medhub.laboratory.critical-escalation.scheduler-enabled",havingValue="true")
public class LaboratoryCriticalEscalationWorker {
    private static final Logger log=LoggerFactory.getLogger(LaboratoryCriticalEscalationWorker.class);
    private final LaboratoryCriticalWorkTenantEnumerator tenants;
    private final LaboratoryCriticalEscalationService service;
    private final int tenantBatchSize;
    private final int notificationBatchSize;

    public LaboratoryCriticalEscalationWorker(LaboratoryCriticalWorkTenantEnumerator tenants,
        LaboratoryCriticalEscalationService service,
        @Value("${medhub.laboratory.critical-escalation.tenant-batch-size:50}") int tenantBatchSize,
        @Value("${medhub.laboratory.critical-escalation.notification-batch-size:25}") int notificationBatchSize) {
        if(tenantBatchSize<1 || tenantBatchSize>100 || notificationBatchSize<1 || notificationBatchSize>100)
            throw new IllegalArgumentException("Escalation worker batch sizes must be between 1 and 100");
        this.tenants=tenants; this.service=service;
        this.tenantBatchSize=tenantBatchSize; this.notificationBatchSize=notificationBatchSize;
    }

    @Scheduled(fixedDelayString="${medhub.laboratory.critical-escalation.poll-interval-ms:5000}",
        initialDelayString="${medhub.laboratory.critical-escalation.initial-delay-ms:10000}")
    public void poll() { pollOnce(); }

    public int pollOnce() {
        List<UUID> tenantIds=tenants.findTenantsWithWork(tenantBatchSize);
        int escalated=0;
        for(UUID tenantId:tenantIds) {
            TenantContext.setTenantId(tenantId);
            try {
                escalated+=service.escalateDueForTenant(tenantId,notificationBatchSize);
            } catch(RuntimeException exception) {
                log.warn("Critical-result escalation tenant batch failed; tenantId={}, failureType={}",
                    tenantId,exception.getClass().getSimpleName());
            } finally {
                TenantContext.clear();
            }
        }
        return escalated;
    }
}
