

## Phase 1.3 implementation update

The current invitation service has advanced beyond the Phase 1.2 foundation described above:

- New invitations require a tenant role ID and optional facility ID. Invitations without an explicit approved role are no longer created.
- The inviter must hold `membership.invite`, `role.manage` and every permission granted by the selected role. Role scope and facility consistency are validated in the database.
- The invitation row stores the role/facility grant, and the private capability resolver allows an invitee without existing tenant membership to resolve only the invitation and tenant IDs from a high-entropy token hash.
- `InvitationAcceptanceService` now implements the core atomic acceptance transaction, including verified OIDC email matching, issuer/subject identity mapping, membership creation/activation, role/facility assignment, invitation consumption and audit append.
- Suspended/deprovisioned accounts and suspended/revoked memberships cannot be reactivated by accepting an invitation. Legacy invitations without an approved role are rejected.
- A PostgreSQL integration test covers resolver behavior and denies direct runtime access to the private capability index.

Still outstanding before HTTP exposure: endpoint/controller, exact-route membership-filter exception, distributed rate limiting, token and request log redaction, reliable delivery outbox/provider, comprehensive concurrency/negative/rollback integration tests and security review. No public invitation acceptance or organization onboarding endpoint is enabled yet.
