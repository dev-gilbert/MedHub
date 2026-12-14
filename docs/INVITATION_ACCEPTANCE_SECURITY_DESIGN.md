

## 8. Implementation status (Phase 1.3)

Implemented on `phase-1/platform-foundation`:

- V6 persists the approved role and optional facility scope on invitations and validates their relationship.
- A private token-hash capability table is maintained by a SECURITY DEFINER trigger. The runtime role cannot read or write the table directly.
- `medhub_resolve_invitation_capability(text)` accepts only the token hash and returns the invitation ID and tenant ID. PUBLIC execution is revoked; the runtime role receives EXECUTE only.
- New invitation creation requires explicit role scope. The inviter must have `membership.invite`, `role.manage` and every permission granted by the selected role.
- `InvitationAcceptanceService` implements verified-email matching, exact issuer/subject identity mapping, locked single-use invitation state, membership activation, stored role/facility assignment, and audit append in one tenant transaction.
- A PostgreSQL integration test verifies capability resolution and direct-index access denial.

Implemented after the initial service foundation:

- Authenticated `POST /api/v1/invitations/accept` controller with a token-only request contract, generic invalid/expired response, no-store headers and no tenant details in the response.
- The tenant membership filter bypasses only the exact POST acceptance route. The OIDC resource-server chain still requires authentication.
- A PostgreSQL-backed rate limiter atomically enforces per-IP and per-token windows. The IP address is HMAC-fingerprinted; the token is represented by its SHA-256 fingerprint. The runtime role cannot inspect the private rate-limit table.
- Terminal invitation states (ACCEPTED, EXPIRED, REVOKED) remove the token from the private capability index.
- PostgreSQL integration tests cover capability isolation, rate-limit thresholds and a successful one-time acceptance flow.

Still outstanding:

- Reliable transactional outbox and email/SMS delivery adapter.
- Broader negative, concurrency and rollback tests (including unverified/mismatched email, suspended identities/memberships and failure at each transactional step).
- Trusted-proxy/ingress configuration for client IP handling, production secret provisioning and a production OIDC provider with verified-email enforcement.
- Security review before production use.

The endpoint is code-complete for the current foundation but is not production-ready until these release gates are met. Section 7 remains in force.
