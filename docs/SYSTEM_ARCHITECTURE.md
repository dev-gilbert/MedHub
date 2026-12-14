# System architecture

## Baseline decisions
Frontend: React + TypeScript. Backend: Java + Spring Boot. Database: PostgreSQL. Cache: Redis only for justified ephemeral workloads. API: versioned REST plus FHIR interoperability adapter. Identity: OIDC/OAuth 2.0 with MFA. Files: private S3-compatible object storage. Runtime: Docker containers. Observability: OpenTelemetry-compatible logs, metrics and traces.

## Architecture style
Start with a modular monolith. Keep domain boundaries strict and extract services only when independent scaling, deployment, ownership or isolation justifies the operational cost.

Modules: platform, identity-access, organization, patient, scheduling, encounter, orders, laboratory, imaging, medication, inventory, inpatient, billing, payments, reporting, documents, integration and audit.

Modules own their domain logic and persistence. Cross-module workflows use application interfaces or domain events, not arbitrary direct table writes.

## Multi-tenancy
Organization is the tenant boundary; facilities, departments and service points are scoped beneath it.
- Every tenant-owned row has non-null tenant_id.
- Tenant context comes from authenticated membership, never an untrusted request parameter alone.
- Apply tenant filters in repositories and PostgreSQL Row-Level Security.
- Composite foreign keys include tenant_id.
- Tenant-scoped uniqueness includes tenant_id.
- Scope background jobs, cache keys, exports, object storage and integration callbacks.
- Continuously test cross-tenant access attempts.
- Offer dedicated database/deployment isolation where contractual requirements justify it.

A control plane may manage subscriptions and provisioning. Platform support does not receive routine clinical access.

## Data and consistency
PostgreSQL is the system of record. Redis is disposable. Object storage holds binaries; the database stores metadata, checksum, classification and retention.
Use ACID transactions, optimistic locking, append-only audit, transactional outbox, idempotency keys and explicit state machines. Signed clinical and financial records are amended or reversed, not silently deleted.

## Runtime topology
TLS ingress; stateless API instances; separate background workers; managed PostgreSQL; private object storage; secrets manager; centralized monitoring; isolated development, staging and production. Hosting region and data residency require legal/customer validation.

## Offline strategy
Do not promise full offline EMR in MVP. Start with autosave, safe retries and clear connectivity state. Any offline mode requires encrypted local storage, device binding, expiry, conflict handling, remote wipe, audit and safe synchronization. Stale offline data must never silently overwrite signed records.

## Observability
Carry correlation ID, tenant identifier, actor/service identity and operation name. Never log patient names, national IDs, diagnoses, tokens or clinical payloads. Monitor latency, errors, queue age, integration failures, database health and backup status.

## Quality gates
No cross-module table writes; no tenant-unaware repository; migrations reviewed; external integrations have timeout/retry/idempotency/reconciliation; clinical transitions are authorized and audited.
