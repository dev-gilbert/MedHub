# Testing and deployment

## Environments
Local, CI, development, staging and production are isolated. Use synthetic fixtures in lower environments. Never copy production patient records unless an approved minimized irreversible de-identification process exists.

## Test strategy
Unit tests: domain rules, state machines, pricing, validation, authorization and idempotency.
Integration tests: PostgreSQL constraints/RLS, transactions, outbox, storage authorization, OIDC and callbacks.
Contract tests: OpenAPI, FHIR profiles, HL7 messages, gateways, RMS, analyzers and PACS.
E2E tests: registration → appointment/queue → encounter → order → invoice/payment → receipt/follow-up.
Non-functional: load, soak, resilience, failover, backup restore, accessibility, security and tenant isolation.

## Critical security tests
Tenant A cannot access Tenant B patient, encounter, invoice, file, search or report. Users cannot elevate role/scope. ID manipulation is denied. Revoked sessions fail. Invalid/replayed webhook rejected. Duplicate callback does not duplicate allocation. Unsafe uploads rejected. Exports are scoped, audited and expire. Logs do not leak restricted data.

## Clinical integrity tests
Signed notes cannot be silently overwritten; amendments preserve prior version and reason; final results require verification; specimens remain linked to correct patient/order; dispensing references authorized prescription; patient merge preserves provenance; payment failure does not erase orders; concurrent edits conflict safely; every transition is audited.

## Payment scenarios
Pending, success, failure, timeout, duplicate/out-of-order callback, invalid signature, provider outage, partial/overpayment, refund, reversal and reconciliation mismatch.

## Database migration
Versioned migrations; test fresh install and upgrade; verify constraints, indexes and RLS. Use expand-migrate-contract for destructive changes. Never run unreviewed migrations in production.

## Pipeline
Pull request: format, lint, type check, unit tests, dependency/security scan. Build immutable artifacts and SBOM. Deploy staging, run migrations and contract/integration/smoke tests, obtain approvals, deploy gradually, then verify health and workflows.

## Production operations
TLS, secrets manager, restricted IAM, encrypted backups, private object storage, centralized logs/metrics/traces, alerting, patching, vulnerability management and incident/disaster runbooks.

## Provisional SLO targets
99.5% monthly availability; p95 under 2 seconds for common interactive reads under agreed load; RPO 15 minutes and RTO 4 hours where selected infrastructure supports them. These are planning targets, not current guarantees; validate by load testing and customer agreement.

## Go-live verification
Tenant/facility configuration, staff permissions, patient identity policy, tariff catalog, clinical templates, integration credentials, payment reconciliation, backup restoration, monitoring, support coverage, training, downtime process, migration reconciliation and signed clinical/privacy/security approvals.
