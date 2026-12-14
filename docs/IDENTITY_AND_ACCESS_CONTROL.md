

## Phase 1.3 implementation update

The following foundations are now implemented on `phase-1/platform-foundation`:

- New invitations persist an explicit tenant role and optional facility scope. The inviter must hold `membership.invite`, `role.manage`, and every permission included in the role being granted.
- The database validates that the selected role is active and that organization/facility scope agrees with the selected facility.
- A private token-capability table is maintained by a migration-owned trigger. The runtime role has no direct privileges on this table.
- `medhub_resolve_invitation_capability(text)` is a narrowly scoped SECURITY DEFINER function. It accepts only the token hash and returns only invitation ID and tenant ID. EXECUTE is revoked from PUBLIC and granted to `medhub_app`.
- `InvitationAcceptanceService` resolves the capability, establishes tenant context before its transaction begins, locks the invitation, requires a literal boolean `email_verified=true`, matches the normalized verified email, resolves the exact OIDC issuer + subject, creates/activates eligible membership, applies only the stored role/facility grant, consumes the invitation and appends the audit event atomically.
- Suspended/deprovisioned users and suspended/revoked memberships are not reactivated by invitation acceptance. Legacy invitations without a role grant are not accepted.
- A PostgreSQL integration test checks minimal capability resolution and proves that the runtime role cannot directly read the private index.

The acceptance service is not yet exposed through HTTP. The exact-path tenant-filter exception, request DTO, distributed rate limiting, token/request log redaction, delivery outbox/provider, additional negative/concurrency/rollback tests and security review remain release gates. The older lifecycle description above should be read with this implementation update: new invitations now require a role grant and a facility ID when the selected role is facility-scoped.
