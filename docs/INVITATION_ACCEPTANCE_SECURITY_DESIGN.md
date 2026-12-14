

## 8. Implementation status (Phase 1.3)

Implemented on `phase-1/platform-foundation`:

- V6 persists the approved role and optional facility scope on invitations and validates their relationship.
- A private token-hash capability table is maintained by a SECURITY DEFINER trigger. The runtime role cannot read or write the table directly.
- `medhub_resolve_invitation_capability(text)` accepts only the token hash and returns the invitation ID and tenant ID. PUBLIC execution is revoked; the runtime role receives EXECUTE only.
- New invitation creation requires explicit role scope. The inviter must have `membership.invite`, `role.manage` and every permission granted by the selected role.
- `InvitationAcceptanceService` implements verified-email matching, exact issuer/subject identity mapping, locked single-use invitation state, membership activation, stored role/facility assignment, and audit append in one tenant transaction.
- A PostgreSQL integration test verifies capability resolution and direct-index access denial.

Not yet implemented or released:

- HTTP controller and exact-route tenant-filter bypass.
- Distributed rate limiting, request-body/token redaction policy and proxy-aware client IP handling.
- Reliable transactional outbox and email/SMS delivery adapter.
- Full acceptance integration coverage for concurrent requests, expired/revoked tokens, mismatched/unverified email, suspended identities/memberships and rollback at each failure point.
- Production identity-provider configuration and security review.

The service is intentionally not reachable over HTTP until those controls are complete. The release gate in Section 7 remains in force.
