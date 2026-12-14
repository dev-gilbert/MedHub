

## Phase 1.3 implementation update

The current invitation service has advanced beyond the Phase 1.2 foundation described above:

- New invitations require a tenant role ID and optional facility ID. Invitations without an explicit approved role are no longer created.
- The inviter must hold `membership.invite`, `role.manage` and every permission granted by the selected role. Role scope and facility consistency are validated in the database.
- The invitation row stores the role/facility grant, and the private capability resolver allows an invitee without existing tenant membership to resolve only the invitation and tenant IDs from a high-entropy token hash.
- `InvitationAcceptanceService` now implements the core atomic acceptance transaction, including verified OIDC email matching, issuer/subject identity mapping, membership creation/activation, role/facility assignment, invitation consumption and audit append.
- Suspended/deprovisioned accounts and suspended/revoked memberships cannot be reactivated by accepting an invitation. Legacy invitations without an approved role are rejected.
- A PostgreSQL integration test covers resolver behavior and denies direct runtime access to the private capability index.

The authenticated invitation acceptance endpoint is now available at `POST /api/v1/invitations/accept`. It requires a validated OIDC JWT, a literal boolean `email_verified=true`, and a matching normalized email. The tenant is derived from the one-time token capability, not a request header. A PostgreSQL rate limiter throttles by HMAC-fingerprinted remote IP and token hash, and terminal invitation states consume the capability. The endpoint is not production-ready until a real OIDC provider, production HMAC secret, trusted ingress/proxy configuration, reliable transactional outbox and email/SMS adapter, expanded negative/concurrency/rollback tests and security review are complete. Organization onboarding/bootstrap endpoints remain unavailable.
