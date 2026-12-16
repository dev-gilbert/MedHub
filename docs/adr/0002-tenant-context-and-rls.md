# ADR 0002: Resolve tenant membership before tenant-scoped work

- Status: Accepted for the initial implementation
- Date: 2026-12-14

## Context
A user may belong to more than one healthcare organization. A tenant ID supplied by a browser is only a requested context and cannot establish authorization. PostgreSQL RLS needs a trusted tenant value for each transaction.

## Decision
Validate the OIDC token, then validate the user's active membership in the selected tenant using the token issuer and subject. Establish request tenant context only after membership verification. A custom Spring JDBC transaction manager sets `app.tenant_id` transaction-locally for each new transaction. RLS policies fail closed when the setting is absent.

## Consequences
- Membership changes take effect on the next request.
- Tenant-owned JDBC operations must participate in Spring-managed transactions.
- Background work requires explicit tenant context and service identity.
- Runtime database credentials must not own tables or bypass RLS.
- The membership bootstrap query must remain narrowly scoped to the requested tenant and verified identity.
- Platform-wide onboarding and support operations need a separately designed control-plane authorization path; they must not weaken clinical tenant RLS.
