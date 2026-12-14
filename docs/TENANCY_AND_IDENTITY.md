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

The current branch adds OIDC JWT validation when an issuer is configured, a fail-closed fallback when it is not, membership verification by issuer/subject, request tenant context and transaction-local RLS context. It does not yet include an OIDC provider tenant configuration, user provisioning/onboarding flow, role/permission enforcement, refresh-token/session UX, break-glass access or PostgreSQL runtime-role provisioning. Do not enable production traffic until these are implemented and tested.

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
