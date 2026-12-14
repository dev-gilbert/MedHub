# Invitation Acceptance Security Design

**Status:** Proposed implementation contract for Phase 1.3  
**Scope:** Accepting a tenant invitation after the invitee authenticates with the configured OIDC provider.  
**Current state:** Invitation creation and revocation primitives exist. Public acceptance is deliberately not exposed yet.

## 1. Security boundary

An invitee normally has no active tenant membership. The current tenant membership filter therefore cannot establish tenant context for an acceptance request. This is intentional: accepting an invitation must not be implemented by weakening the membership filter, allowing anonymous tenant selection, disabling RLS, or granting the application runtime role `BYPASSRLS`.

The acceptance use case needs a narrowly scoped capability-resolution step:

1. The caller presents the raw, high-entropy invitation token over HTTPS and an authenticated OIDC access token.
2. The backend hashes the invitation token with SHA-256. It never logs or persists the raw token.
3. A narrowly scoped database capability resolver looks up the hash and returns only the invitation ID and tenant ID. It must not accept a caller-supplied tenant ID or identity claims as proof.
4. The service sets `app.tenant_id` transaction-locally for that tenant, then reads and locks the invitation under normal tenant RLS.
5. All remaining reads and writes use the ordinary runtime role and normal tenant policies.

A suitable database implementation is a private token-hash index plus a `SECURITY DEFINER` resolver function with a fixed `search_path`, a minimal return shape, and EXECUTE revoked from PUBLIC and granted only to the runtime role. The index itself must not be directly readable or writable by the runtime role. The function must perform an exact hash lookup only; it must not accept an organization ID, email address, issuer, subject, or role as authorization input. A 256-bit random token makes the hash a bearer capability, not a guessable tenant selector.

The migration must be reviewed against the actual PostgreSQL role ownership and FORCE ROW LEVEL SECURITY configuration before release. Do not introduce a broad RLS exception or general-purpose privileged function.

## 2. OIDC identity proof

Acceptance requires a validated JWT from the configured issuer and all of the following:

- A non-empty `iss` and `sub` from the validated JWT.
- An explicit boolean `email_verified = true` claim. A missing, string-valued, or false claim is rejected.
- A non-empty email claim, normalized with trim and locale-independent lowercase.
- Exact normalized match between the verified OIDC email and the invitation's normalized email.

The stable identity key is the pair `(issuer, subject)`, never email alone. If an `app_users` row already exists for that exact identity, it must be active and its account must not be silently linked to a different identity. If no row exists, create it inside the same transaction using the validated issuer and subject. Do not accept identity fields supplied in the request body.

## 3. Atomic acceptance transaction

The service must execute one database transaction:

1. Resolve the invitation capability from the token hash.
2. Establish transaction-local tenant context and matching `TenantContext`.
3. Select the invitation by ID and token hash `FOR UPDATE`.
4. Require status `PENDING` and `expires_at > now()`. Expired invitations must be marked `EXPIRED` in a controlled transaction; revoked invitations are never accepted.
5. Verify the OIDC email against `invited_email`.
6. Resolve or create the `app_users` identity using exact issuer and subject.
7. Create the tenant membership or activate only an existing `INVITED` membership. Never reactivate `SUSPENDED` or `REVOKED` memberships through invitation acceptance.
8. Apply only the role and facility scope already stored on the invitation. The request cannot supply or elevate roles. Facility-scoped grants require facility membership and must pass the existing database trigger.
9. Mark the invitation `ACCEPTED`, recording `accepted_at` and `accepted_by_user_id`.
10. Append a tenant audit event in the same transaction.
11. Commit. Any failure rolls back identity, membership, role assignment, invitation state and audit event together.

The row lock and conditional status transition must make concurrent acceptance one-time. A retry by the same identity after a successful commit may return a generic already-accepted result, but must not create additional memberships or assignments. A different identity must never reuse an accepted token.

## 4. Invitation scope

Before implementing acceptance, extend the invitation schema to persist the inviter-approved access grant:

- Required tenant role ID.
- Optional facility ID for facility-scoped roles.
- A database constraint/trigger ensuring the role belongs to the same tenant and its scope agrees with the facility field.
- A tenant-aware foreign key to the facility when one is selected.

The inviter must be authorized to grant that exact role and facility scope. Do not allow arbitrary role IDs or permission keys from the client. System-owner and privileged platform roles require a separate, explicit policy and must not be assignable through ordinary invitations.

## 5. HTTP endpoint requirements

Do not add the public endpoint until the capability resolver and transaction are implemented and tested.

Proposed endpoint:

`POST /api/v1/invitations/accept`

- Requires OIDC bearer authentication.
- Request body contains only the raw invitation token.
- Does not require `X-Tenant-ID`; tenant is derived only from the token capability resolver.
- The tenant membership filter may skip this one exact route only after the endpoint is wired to the dedicated acceptance service. All other routes remain unchanged.
- Apply rate limiting by IP and a privacy-preserving token fingerprint; never log request bodies or raw tokens.
- Return generic invalid/expired/revoked/unknown-token responses to avoid disclosing invitation or tenant existence.
- Do not return organization details, membership details, or role details until normal tenant authorization is established.
- Prevent caching and redact token values from application, proxy, tracing and error logs.

## 6. Required tests

Use PostgreSQL integration tests with the restricted `medhub_app` runtime role, not H2-only substitutes.

- Valid verified email and token accept successfully.
- Missing, false, or non-boolean `email_verified` is rejected.
- Email mismatch is rejected.
- Wrong issuer/subject cannot claim an existing account by email.
- Expired, revoked, malformed and unknown tokens fail closed.
- Suspended/deprovisioned app users cannot accept.
- Suspended/revoked memberships are not reactivated.
- Existing invited membership becomes active exactly once.
- Two concurrent acceptance attempts produce one state transition and one grant.
- Cross-tenant invitation reads/writes remain blocked by RLS.
- The runtime role cannot read or modify the private token index directly.
- The resolver cannot be called by PUBLIC and cannot return more than the minimal capability tuple.
- Role/facility scope cannot be altered by request data.
- Failure at any step leaves no partial identity, membership, role, audit or invitation update.
- Raw invitation tokens never appear in logs, audit metadata, database rows or test failure output.

## 7. Release gate

Invitation acceptance is not production-ready until the migration, resolver function, service, endpoint, PostgreSQL concurrency tests, rate limiting, token redaction and security review are complete. Until then, keep acceptance unavailable and use only the existing invitation primitives behind trusted internal delivery workflows.
