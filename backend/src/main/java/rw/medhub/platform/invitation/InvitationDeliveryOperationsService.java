package rw.medhub.platform.invitation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.tenant.TenantContext;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Tenant-scoped operational queries and guarded dead-letter recovery actions. */
@Service
public class InvitationDeliveryOperationsService {
    private final JdbcTemplate jdbc;
    private final AuditEventService audit;

    public InvitationDeliveryOperationsService(JdbcTemplate jdbc, AuditEventService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public QueueHealth queueHealth() {
        UUID tenantId = requireTenant();
        var counts = jdbc.queryForMap("""
            select count(*) filter (where status = 'PENDING') as pending,
                   count(*) filter (where status = 'PROCESSING') as processing,
                   count(*) filter (where status = 'RETRY') as retry,
                   count(*) filter (where status = 'DEAD_LETTER') as dead_letter,
                   count(*) filter (where status = 'DELIVERED') as delivered,
                   count(*) filter (where status = 'CANCELLED') as cancelled,
                   coalesce(avg(extract(epoch from (delivered_at - created_at)))
                       filter (where status = 'DELIVERED'), 0) as avg_delivery_seconds,
                   coalesce(max(extract(epoch from (delivered_at - created_at)))
                       filter (where status = 'DELIVERED'), 0) as max_delivery_seconds,
                   coalesce(sum(failure_count), 0) as total_failures
              from invitation_delivery_outbox where tenant_id = ?
            """, tenantId);
        List<FailureCount> failures = jdbc.query("""
            select coalesce(last_error_code, 'UNKNOWN') as error_code, sum(failure_count) as occurrences
              from invitation_delivery_outbox
             where tenant_id = ? and failure_count > 0
             group by coalesce(last_error_code, 'UNKNOWN')
             order by sum(failure_count) desc, error_code asc limit 10
            """, (rs, n) -> new FailureCount(rs.getString("error_code"), rs.getLong("occurrences")), tenantId);
        Boolean dueWork = jdbc.queryForObject("""
            select exists (
                select 1
                  from invitation_delivery_outbox outbox
                  join tenant_invitations invitation
                    on invitation.tenant_id = outbox.tenant_id and invitation.id = outbox.invitation_id
                 where outbox.tenant_id = ? and invitation.status = 'PENDING'
                   and (invitation.expires_at <= now()
                     or (invitation.expires_at > now() and (
                         (outbox.status in ('PENDING', 'RETRY') and outbox.next_attempt_at <= now())
                         or (outbox.status = 'PROCESSING' and outbox.lease_expires_at <= now())
                     )))
            )
            """, Boolean.class, tenantId);
        Instant latestHeartbeat = jdbc.queryForObject(
            "select max(last_seen_at) from invitation_worker_heartbeats where tenant_id = ?",
            (rs, n) -> rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toInstant(), tenantId);
        boolean workerStale = Boolean.TRUE.equals(dueWork)
            && (latestHeartbeat == null || latestHeartbeat.isBefore(Instant.now().minusSeconds(30)));
        List<WorkerStatus> workers = jdbc.query("""
            select worker_id, last_seen_at, last_poll_at, last_success_at, last_failure_code
              from invitation_worker_heartbeats where tenant_id = ?
             order by last_seen_at desc
            """, (rs, n) -> {
                Instant seen = rs.getTimestamp("last_seen_at").toInstant();
                return new WorkerStatus(rs.getString("worker_id"), seen,
                    rs.getTimestamp("last_poll_at") == null ? null : rs.getTimestamp("last_poll_at").toInstant(),
                    rs.getTimestamp("last_success_at") == null ? null : rs.getTimestamp("last_success_at").toInstant(),
                    rs.getString("last_failure_code"), Boolean.TRUE.equals(dueWork)
                        && seen.isBefore(Instant.now().minusSeconds(30)));
            }, tenantId);
        return new QueueHealth(number(counts, "pending"), number(counts, "processing"),
            number(counts, "retry"), number(counts, "dead_letter"), number(counts, "delivered"),
            number(counts, "cancelled"), number(counts, "total_failures"), decimal(counts, "avg_delivery_seconds"),
            decimal(counts, "max_delivery_seconds"), workerStale, failures, workers);
    }

    @Transactional(readOnly = true)
    public List<DeadLetter> deadLetters(int limit) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("Limit must be 1–100");
        UUID tenantId = requireTenant();
        return jdbc.query("""
            select outbox.id, outbox.invitation_id, outbox.attempt_count, outbox.max_attempts,
                   outbox.last_error_code, outbox.created_at, outbox.updated_at,
                   invitation.expires_at
              from invitation_delivery_outbox outbox
              join tenant_invitations invitation
                on invitation.tenant_id = outbox.tenant_id and invitation.id = outbox.invitation_id
             where outbox.tenant_id = ? and outbox.status = 'DEAD_LETTER'
             order by outbox.updated_at desc limit ?
            """, (rs, n) -> new DeadLetter(rs.getObject("id", UUID.class),
                rs.getObject("invitation_id", UUID.class), rs.getInt("attempt_count"),
                rs.getInt("max_attempts"), rs.getString("last_error_code"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant()), tenantId, limit);
    }

    @Transactional
    public boolean replay(UUID outboxId) {
        UUID tenantId = requireTenant();
        int changed = jdbc.update("""
            update invitation_delivery_outbox outbox
               set status = 'RETRY', attempt_count = 0, next_attempt_at = now(),
                   lease_owner = null, lease_expires_at = null,
                   payload_erased_at = null, updated_at = now()
              from tenant_invitations invitation
             where outbox.tenant_id = ? and outbox.id = ?
               and invitation.tenant_id = outbox.tenant_id
               and invitation.id = outbox.invitation_id
               and outbox.status = 'DEAD_LETTER'
               and octet_length(outbox.payload_ciphertext) > 0
               and invitation.status = 'PENDING' and invitation.expires_at > now()
            """, tenantId, outboxId);
        audit.record("INVITATION_DELIVERY_REPLAYED", "INVITATION_DELIVERY", outboxId.toString(),
            changed == 1 ? AuditEventService.Outcome.SUCCESS : AuditEventService.Outcome.DENIED,
            changed == 1 ? "OPERATOR_REPLAY" : "NOT_REPLAYABLE", null, null,
            Map.of("outboxId", outboxId.toString()));
        return changed == 1;
    }

    @Transactional
    public boolean cancel(UUID outboxId) {
        UUID tenantId = requireTenant();
        int changed = jdbc.update("""
            update invitation_delivery_outbox
               set status = 'CANCELLED', payload_ciphertext = ''::bytea,
                   payload_erased_at = now(), lease_owner = null, lease_expires_at = null,
                   updated_at = now()
             where tenant_id = ? and id = ?
               and status in ('PENDING', 'RETRY', 'DEAD_LETTER', 'PROCESSING')
            """, tenantId, outboxId);
        audit.record("INVITATION_DELIVERY_CANCELLED", "INVITATION_DELIVERY", outboxId.toString(),
            changed == 1 ? AuditEventService.Outcome.SUCCESS : AuditEventService.Outcome.DENIED,
            changed == 1 ? "OPERATOR_CANCEL" : "NOT_CANCELLABLE", null, null,
            Map.of("outboxId", outboxId.toString()));
        return changed == 1;
    }

    @Transactional
    public void heartbeat(String workerId, boolean pollSucceeded, String safeFailureCode) {
        UUID tenantId = requireTenant();
        if (workerId == null || workerId.isBlank() || workerId.length() > 120)
            throw new IllegalArgumentException("Invalid worker ID");
        String failure = safeFailureCode == null ? null :
            safeFailureCode.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9_:-]", "_").substring(0,
                Math.min(safeFailureCode.length(), 120));
        jdbc.update("""
            insert into invitation_worker_heartbeats
                (tenant_id, worker_id, last_seen_at, last_poll_at, last_success_at, last_failure_code)
            values (?, ?, now(), now(), case when ? then now() else null end, ?)
            on conflict (tenant_id, worker_id) do update
               set last_seen_at = now(), last_poll_at = now(),
                   last_success_at = case when excluded.last_success_at is not null
                                          then now() else invitation_worker_heartbeats.last_success_at end,
                   last_failure_code = excluded.last_failure_code
            """, tenantId, workerId, pollSucceeded, failure);
    }

    private UUID requireTenant() {
        UUID tenant = TenantContext.getTenantId();
        if (tenant == null) throw new IllegalStateException("Tenant context is required");
        return tenant;
    }
    private long number(Map<String,Object> row, String key) { return ((Number) row.get(key)).longValue(); }
    private double decimal(Map<String,Object> row, String key) { return ((Number) row.get(key)).doubleValue(); }

    public record QueueHealth(long pending, long processing, long retry, long deadLetter,
        long delivered, long cancelled, long totalFailures, double averageDeliverySeconds, double maxDeliverySeconds, boolean workerStale,
        List<FailureCount> topFailureCodes, List<WorkerStatus> workers) {}
    public record FailureCount(String errorCode, long occurrences) {}
    public record WorkerStatus(String workerId, Instant lastSeenAt, Instant lastPollAt,
        Instant lastSuccessAt, String lastFailureCode, boolean stale) {}
    public record DeadLetter(UUID id, UUID invitationId, int attempts, int maxAttempts,
        String safeErrorCode, Instant createdAt, Instant updatedAt, Instant invitationExpiresAt) {}
}
