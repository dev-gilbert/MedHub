# Organization onboarding and invitation workflow

## Status

Phase 1.2B design and application-service foundation. The database and backend now contain tenant roles, permission checks, invitation token generation, invitation create/revoke services and append-only audit writes. No public organization-onboarding or invitation HTTP endpoints are enabled. No email/SMS delivery adapter or production identity provider is configured.

## Product workflow

An organization is onboarded through a controlled request and approval process. The first release must not permit anonymous users to create active tenants or appoint themselves as organization owners.

1. An organization representative submits an onboarding request through an approved channel.
2. A platform operator verifies the organization's identity, legal name, facility details and authorized owner contact.
3. The platform operator approves or rejects the request. The decision and operator identity are recorded.
4. A trusted provisioning operation creates the tenant in PENDING state, its first facility, the owner identity mapping, owner membership, owner role, role permissions and initial facility membership atomically.
5. The owner receives a one-time invitation through a configured delivery adapter.
6. The owner authenticates with the configured OIDC provider, verifies the invited email, accepts the invitation and activates the tenant according to the approval workflow.
7. The owner completes organization profile and facility configuration, then invites additional staff with least-privilege roles.

The organization must not become ACTIVE until its onboarding checks are complete. Do not use the public tenant API runtime credential as a cross-tenant provisioning credential.

## Trust boundaries

- Authentication is delegated to OIDC. MedHub validates issuer, audience, signature, expiry and required claims.
- Email is not a user identity key. Bind accounts by exact issuer + subject.
- An invitation is bound to one tenant and one normalized email address.
- Invitation acceptance requires a valid token, unexpired PENDING record and an OIDC-authenticated identity with a verified matching email.
- Platform operators and organization users are separate authorization domains.
- Platform approval does not grant platform operators access to patient records.
- Tenant bootstrap is a control-plane operation, not a general-purpose tenant-context bypass.
- The ordinary `medhub_app` role remains non-owner, non-superuser and NOBYPASSRLS.

## Trusted tenant bootstrap requirements

The bootstrap implementation must be a separate, narrowly scoped control-plane path. Before implementation, choose and document one of these deployment patterns:

- A separate provisioning service with a dedicated credential unavailable to the ordinary API process; or
- A restricted operator CLI/job with short-lived credentials and explicit approval records.

Do not add BYPASSRLS to `medhub_app`, do not make it a table owner, and do not expose a generic SQL function that accepts caller-supplied identity claims as proof of identity.

The bootstrap transaction must:
- Validate an approved onboarding request and a verified OIDC owner identity.
- Create the organization in PENDING status.
- Create the first facility.
- Resolve or create the global app user by exact issuer + subject.
- Create one active tenant membership and one facility membership.
- Create tenant-owned Organization Owner and Facility Administrator roles from reviewed permission templates.
- Assign those roles with explicit scope.
- Create a one-time invitation or owner activation record using a token hash.
- Write an append-only platform audit event.
- Commit all related records together or roll back everything.

Idempotency must be based on the onboarding request ID and stable external identity, not on display name or email alone. Duplicate requests must not create duplicate tenants, users, memberships or facilities.

## Invitation service contract

The current `InvitationService`:
- Requires an active tenant context and `membership.invite` permission for creation.
- Requires `membership.manage` permission for revocation.
- Normalizes the invited email.
- Generates a cryptographically random 256-bit URL-safe token.
- Stores only a SHA-256 token hash, tenant, inviter, expiry and lifecycle status.
- Defaults to a 72-hour expiry.
- Returns the raw token only to its trusted caller so a delivery adapter can send it.
- Writes an audit event for creation and revocation.

The token must never appear in application logs, analytics, exception messages, database records, browser history or support tickets. A delivery adapter must use a secure provider integration and must not silently discard delivery failures.

Before exposing HTTP endpoints, add:
- A transactional outbox or equivalent reliable delivery mechanism.
- An email/SMS provider adapter with retry, dead-letter handling and delivery status.
- Rate limits and abuse controls.
- A one-time acceptance operation that checks token hash, expiry, status and verified OIDC email.
- Concurrency protection so two simultaneous acceptance attempts cannot both succeed.
- Atomic creation/resolution of app user, membership and facility memberships.
- Idempotent acceptance and explicit rejection of expired/revoked/reused tokens.
- Generic external responses that do not reveal whether an email has an existing account.

## Audit events

The current `AuditEventService` writes tenant-scoped events with the authenticated OIDC actor, resource, outcome, reason/correlation fields and minimized metadata. The database rejects UPDATE/DELETE and the runtime role lacks UPDATE/DELETE/TRUNCATE privileges.

The service is not yet a complete platform audit solution. Platform-level onboarding approvals and tenant bootstrap require a separate platform audit stream because they occur before a tenant context exists. Do not fabricate a tenant ID for platform actions.

## Acceptance criteria before release

- Only approved requests can create a tenant.
- No public or unauthenticated tenant bootstrap exists.
- The ordinary API role cannot bypass RLS or perform cross-tenant bootstrap.
- A tenant, first facility, owner membership and initial role assignments are created atomically.
- Invitations are one-time, short-lived, email-bound and stored as hashes.
- Delivery failure is visible and recoverable without exposing raw tokens.
- Duplicate onboarding and concurrent invitation acceptance are safe.
- Role grants are least privilege and facility scope is enforced.
- All onboarding, invitation and role changes are auditable.
- Automated PostgreSQL integration tests prove isolation and rollback behavior.
- Security review and healthcare stakeholder review are complete before production use.
