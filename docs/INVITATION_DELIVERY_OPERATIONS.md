# Invitation delivery operations

This runbook covers the invitation-delivery outbox only. It is not a general HIMS incident-response procedure.

## Operational API

All endpoints are tenant-scoped. The authenticated request must select a tenant through the normal membership filter. PostgreSQL RLS remains the data boundary.

| Method | Endpoint | Permission |
|---|---|---|
| GET | `/api/v1/operations/invitation-delivery/health` | `invitation.operations.read` |
| GET | `/api/v1/operations/invitation-delivery/dead-letters?limit=50` | `invitation.operations.read` |
| POST | `/api/v1/operations/invitation-delivery/dead-letters/{id}/replay` | `invitation.delivery.replay` |
| POST | `/api/v1/operations/invitation-delivery/{id}/cancel` | `invitation.delivery.cancel` |

The maximum dead-letter page size is 100. The health response includes pending, processing, retry, dead-letter, delivered and cancelled counts; cumulative attempt failures; average and maximum successful delivery latency; top safe error codes; and worker heartbeat observations.

## Sensitive-data rules

Operational responses must never contain:
- Plain invitation tokens or full acceptance URLs.
- Encrypted payload bytes or encryption key material.
- Recipient email addresses.
- Provider response bodies, credentials or raw exception messages.

Dead-letter records expose only outbox/invitation identifiers, attempt counters, a sanitized error code and timestamps. Treat identifiers as internal operational data and restrict access accordingly.

## Queue interpretation

- **PENDING:** waiting for its first delivery attempt.
- **PROCESSING:** leased to a worker. An expired lease can be reclaimed.
- **RETRY:** failed attempt with a future retry time.
- **DEAD_LETTER:** maximum attempts exhausted or an exhausted lease was retired. The payload remains encrypted only to support an eligible operator replay.
- **DELIVERED:** provider adapter reported success and encrypted payload was erased.
- **CANCELLED:** delivery was cancelled and encrypted payload was erased.

Delivery latency is measured from outbox creation to successful delivery. Cumulative failure counts remain available after a retry eventually succeeds. Error-code groups report the most recent safe error code for each outbox item, weighted by its cumulative failure count.

## Dead-letter recovery

1. Inspect queue health and the safe error-code breakdown.
2. Open the dead-letter list and identify the outbox item.
3. Confirm the provider/configuration cause has been resolved.
4. Confirm the invitation is still PENDING and has not expired.
5. Invoke replay only with the dedicated `invitation.delivery.replay` permission.
6. Confirm the job moves to RETRY/PROCESSING and ultimately DELIVERED, or returns to DEAD_LETTER with a new safe error code.

Replay resets the attempt counter and schedules an immediate retry. It reuses the original encrypted token and recipient held by the outbox. It does not accept token, recipient, role, tenant or invitation expiry overrides from the operator request.

If the invitation has expired, been accepted or revoked, replay is rejected. Cancel the old outbox item if it is still present, then issue a new invitation through the normal invitation workflow. Do not attempt to reconstruct or manually resend the original token.

## Cancellation and in-flight work

Cancellation requires `invitation.delivery.cancel`. It changes eligible active/dead-letter states to CANCELLED, clears the lease and erases encrypted payload. Cancellation cannot recall a provider request that has already left the worker process. A worker that later attempts to mark the item delivered must not overwrite the cancelled state.

Acceptance, revocation and expiry also cancel associated dead-letter records and erase their encrypted payload. The cleanup process runs under the tenant context.

## Worker heartbeat and stale detection

The worker writes a tenant-scoped heartbeat while processing a tenant returned by the trusted work enumerator. A worker is labelled stale only when the tenant has due/reclaimable work and its latest heartbeat is absent or older than 30 seconds. This is an observation of worker activity for that tenant, not a definitive global process-health signal. A tenant with no eligible delivery work may have no recent heartbeat. Use infrastructure process health and deployment monitoring as the authoritative global worker liveness check.

The worker must remain a separate non-web process using the `medhub_worker` database identity. It must never use API credentials. Keep `MEDHUB_INVITATION_DELIVERY_ENABLED` and `MEDHUB_INVITATION_WORKER_SCHEDULER_ENABLED` false until a real sender adapter, secrets and deployment controls have been reviewed.

## Incident handling

### Queue is growing
- Check pending/retry counts and oldest relevant timestamps.
- Check whether the dedicated worker process is running and whether its database connection is healthy.
- Review safe failure-code counts.
- Verify the sender adapter and provider availability.
- Do not increase retry limits blindly.

### Repeated provider failures
- Identify the safe error category and correlate with provider-side operational telemetry.
- Keep provider response bodies and credentials out of MedHub logs and audit metadata.
- Resolve the provider/configuration fault before replay.
- Use bounded replay and observe the resulting queue state.

### Worker appears stale
- Check deployment/process health, restart count, database connectivity and worker logs.
- Logs may include tenant ID and exception class only. Do not add recipient, token, full URL or provider response details.
- Check whether the tenant has eligible work; no eligible work can explain the absence of a recent tenant heartbeat.

### Suspected duplicate delivery
Delivery is at-least-once. A worker can send successfully and crash before recording DELIVERED, causing a retry. Use the outbox idempotency key with provider-supported idempotency. The current repository has no concrete provider adapter, so provider-specific idempotency remains a release gate.

## Data retention and key rotation

Dead-letter payloads remain AES-256-GCM encrypted and use tenant/outbox/invitation-bound associated data. They remain available only while the invitation is pending and unexpired. Successful delivery, cancellation, acceptance, revocation and expiry erase ciphertext. Keep each previous encryption key version until every retained outbox payload using it has been delivered or erased.

## Monitoring integration still required

The health endpoint provides pull-based operational data, but this phase does not yet configure Prometheus/OpenTelemetry export, alert rules, dashboards, deployment manifests or process supervision. Add those at deployment time with bounded labels and no recipient/token dimensions. Define alerts for sustained queue growth, oldest pending age, elevated cumulative failure rate, dead-letter growth and actual worker process health.
