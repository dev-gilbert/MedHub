

## Phase 1.3 implementation update

The following foundations are now implemented on `phase-1/platform-foundation`:

- New invitations persist an explicit tenant role and optional facility scope. The inviter must hold `membership.invite` and `role.manage`. Custom roles are permission-ceiling checked. Predefined outpatient system roles use explicit scoped appointment permissions: `role.assign.operational_templates` for receptionist/cashier/facility-admin templates, `role.assign.clinical_templates` for triage nurse/clinician templates, and `role.assign.governance` for facility-admin/clinical-governance appointment where configured. These appointment permissions do not grant the appointed clinical or financial capabilities to the inviter.
- The database validates that the selected role is active and that organization/facility scope agrees with the selected facility.
- A private token-capability table is maintained by a migration-owned trigger. The runtime role has no direct privileges on this table.
- `medhub_resolve_invitation_capability(text)` is a narrowly scoped SECURITY DEFINER function. It accepts only the token hash and returns only invitation ID and tenant ID. EXECUTE is revoked from PUBLIC and granted to `medhub_app`.
- `InvitationAcceptanceService` resolves the capability, establishes tenant context before its transaction begins, locks the invitation, requires a literal boolean `email_verified=true`, matches the normalized verified email, resolves the exact OIDC issuer + subject, creates/activates eligible membership, applies only the stored role/facility grant, consumes the invitation and appends the audit event atomically.
- Suspended/deprovisioned users and suspended/revoked memberships are not reactivated by invitation acceptance. Legacy invitations without a role grant are not accepted.
- A PostgreSQL integration test checks minimal capability resolution and proves that the runtime role cannot directly read the private index.

The authenticated `POST /api/v1/invitations/accept` endpoint is now exposed. It skips tenant membership filtering only for that exact POST route; the normal resource-server chain still requires a valid OIDC bearer token. The endpoint accepts only the token field, returns no tenant/role details, disables caching and maps invalid/expired tokens to a generic response. A database-backed distributed limiter uses an HMAC fingerprint of the remote IP plus the SHA-256 token fingerprint (defaults: 30/IP and 5/token per 15-minute window). Accepted, expired and revoked invitations are removed from the private capability index. Remaining release gates include reliable email/SMS outbox delivery, trusted-proxy/ingress configuration, comprehensive failure/rollback/concurrency tests and security review. The older lifecycle description above should be read with this implementation update: new invitations require an approved role and a facility ID when the selected role is facility-scoped. The endpoint remains unusable until a real OIDC issuer and verified-email claim policy are configured.


## Phase 1.4 invitation delivery outbox

Invitation creation now writes an encrypted delivery intent in the same tenant transaction as the invitation and audit event. The new outbox table is forced-RLS and tenant-scoped. Invitation tokens are encrypted with AES-256-GCM using tenant/outbox/invitation-bound associated data; only ciphertext and a key version are stored. The raw token is no longer returned from the invitation service. Pending delivery payloads are erased when an invitation is accepted or revoked.

This is the durable persistence layer only. A leased dispatcher, provider adapter, retry/dead-letter processing, automatic expiry cleanup and separate worker identity are not implemented yet. The example encryption key is for local development only; deployed environments must use a random key from a secret manager and preserve old key versions until all corresponding jobs are erased.


### Phase 1.5 delivery dispatcher

The outbox now supports bounded per-tenant batch claiming with PostgreSQL SKIP LOCKED, expiring worker leases, stale-worker fencing, bounded attempts, exponential retry and dead-letter transition. Delivered, cancelled and dead-lettered jobs have their encrypted token payload erased. Expired invitations are transitioned and their pending delivery payloads are erased. The provider-neutral InvitationDeliverySender port and dispatcher are present, but the dispatcher is disabled by default and no provider implementation, scheduler or trusted tenant enumerator exists yet. Delivery is at-least-once, not exactly-once.

## Phase 2 outpatient role templates

V38 seeds facility-scoped system templates for Receptionist, Triage Nurse, Clinician and Cashier/Billing Officer for existing and newly onboarded organizations. V32 provides the Clinical Governance Lead template. Facility Administrator is created during organization onboarding.

- Organization owners can appoint operational, clinical and governance templates through separate appointment permissions.
- Facility administrators can appoint operational templates, including another facility administrator within their assigned facility, but cannot appoint clinical or governance templates.
- The inviter does not inherit the target role's permissions.
- Custom roles remain subject to the original permission ceiling: an inviter cannot grant permissions they do not hold.
- Clinical governance approval is separate from triage recording and must be performed by a different user from the protocol author.
