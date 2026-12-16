# Tenant identity and database isolation

## Request contract

1. The OIDC provider authenticates the user and issues a signed access token.
2. The API validates signature, issuer, expiry and the configured audience.
3. The client selects an organization using `X-Tenant-ID`. This header is an untrusted selector, not proof of access.
4. The API resolves the token's issuer and subject against the internal user identity and verifies an active membership in the selected organization.
5. Only after verification does the request receive a server-side tenant context.
6. Each database transaction sets PostgreSQL `app.tenant_id` with transaction-local `set_config(..., true)`.
7. PostgreSQL RLS policies and tenant-aware foreign keys enforce the boundary below application repositories.
8. The request filter clears its thread-local tenant context in a `finally` block.

A missing, malformed or unauthorized tenant selection fails closed. Never accept a tenant identifier as authorization by itself.

## Identity mapping

The identity provider owns authentication and MFA. MedHub stores an internal user record mapped by the exact OIDC issuer and subject pair. Do not use email as the stable identity key. Email and display name are profile attributes and may change.

Membership state is checked on each request in this initial implementation. Future caching must have short, explicit invalidation behavior for suspensions and revocations.

## Transaction requirements

Tenant-owned database access must run inside a Spring-managed transaction so the custom transaction manager can establish transaction-local PostgreSQL context. Avoid raw connections and non-transactional JDBC access to tenant-owned tables. Background jobs and message consumers must establish an explicit service identity and tenant context for each job; they must not inherit request thread-local state.

## Database roles

Use separate database principals:
- Migration principal owns schema objects and applies Flyway migrations.
- Runtime principal is not a superuser, table owner or `BYPASSRLS` role.
- Runtime principal receives only required DML privileges.
- Never use the migration principal in the running API.

A PostgreSQL superuser can bypass RLS. RLS tests must execute as the actual non-owner runtime role.

## Current implementation boundary

The current `phase-1/platform-foundation` branch has moved beyond the original minimal tenant-context scaffold. Implemented platform controls include:

- OIDC JWT signature, issuer and audience validation, with protected routes failing closed when identity configuration is absent.
- Stable identity mapping by exact issuer + subject, active tenant-membership verification and server-side request tenant context.
- Transaction-local PostgreSQL tenant context and forced RLS on tenant-owned tables.
- Tenant-aware composite foreign keys and unique constraints.
- Separate migration, API runtime and worker database roles; the API runtime role is non-owner, non-superuser and does not have BYPASSRLS.
- A restricted non-login control-plane capability for verified-identity organization onboarding.
- Organization/facility/department/service-point setup, scoped role templates, invitations and membership administration.
- Facility-scoped authorization and PostgreSQL integration coverage for tenant isolation and selected administrative safeguards.
- Keycloak Authorization Code + PKCE browser flow, local realm TOTP enrollment policy, audit pipeline and worker tenant context.

See [Organization onboarding and administration](ORGANIZATION_ONBOARDING_AND_ADMINISTRATION.md), [Phase 1.10 identity and admin portal](PHASE_1_10_IDENTITY_AND_ADMIN_PORTAL.md), and the [Phase 1 checklist](PHASE_1_PLATFORM_FOUNDATION_CHECKLIST.md) for exact scope and remaining gates.

These implementations are not production approval. The local Keycloak realm is not a production realm. A fresh-realm real-browser login/TOTP/onboarding smoke test, production MFA enforcement, managed secret custody, production database/network/backups, monitoring/alert ownership and independent security/privacy/legal/hosting approval remain outstanding.

## Remaining security and operational boundaries

- Production OIDC realm/issuer, strict HTTPS redirect/origin configuration, MFA enforcement, brute-force controls, administrator separation and tested identity backup/restore.
- Managed secret store, production key custody, least-privilege access review, rotation/revocation and recovery drills.
- Production PostgreSQL private networking, TLS verification, encryption at rest, encrypted backups, PITR and restore validation.
- Expanded adversarial tenant/facility isolation, transaction rollback, connection-pool reuse and concurrency testing.
- Audit retention/archive integrity, privileged review workflow and incident/legal retention policy.
- Session revocation, account deprovisioning, recovery and time-limited break-glass governance.
- Production logs, alert rules, traces, SLOs, on-call ownership and incident response.

## Required security tests before merge

- Valid token + active membership can access only the selected tenant.
- Valid token + no membership is denied.
- Suspended/revoked user or membership is denied.
- Missing/malformed tenant selector is rejected.
- Cross-tenant SELECT returns no rows; cross-tenant INSERT/UPDATE is rejected.
- Tenant context is cleared after normal, exceptional and asynchronous request paths.
- Runtime database role cannot bypass RLS or read data without tenant context.
- Tenant IDs cannot be switched inside a transaction.
- Background jobs establish and clear their own tenant context.
