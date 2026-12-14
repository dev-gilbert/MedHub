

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


## 8.1 Transactional invitation-delivery outbox (Phase 1.4)

Implemented on the same foundation branch:

- V9 creates invitation_delivery_outbox, a tenant-owned table protected by forced PostgreSQL RLS. It references the invitation using a tenant-aware foreign key; V10 adds the required (tenant_id, id) candidate key.
- InvitationService.create inserts the invitation, encrypted delivery intent and audit event within its existing Spring transaction. Any failure rolls the entire operation back.
- The invitation token remains SHA-256 hashed in tenant_invitations. The delivery copy is encrypted using AES-256-GCM with a fresh 96-bit nonce, 128-bit authentication tag and associated data binding the ciphertext to tenant, outbox and invitation IDs.
- Only ciphertext and a key-version identifier are persisted. The raw token is no longer returned from InvitationService.create.
- Revoking or accepting an invitation cancels pending/retry delivery jobs and erases their ciphertext.
- Unit and PostgreSQL integration tests cover authenticated encryption, associated-data tampering, key-version rejection, tenant-scoped persistence and ciphertext-only storage.

The current slice persists delivery intent but does not yet send messages. A leased FOR UPDATE SKIP LOCKED dispatcher, retry/backoff/dead-letter handling, payload expiry cleanup, provider adapter and delivery observability remain outstanding. No email/SMS provider credentials or sender have been configured.

Production requirements:
- Replace the local example AES key with a unique random 32-byte key held in a secret manager. Retain key-versioned decryption support during rotation; never rotate by simply overwriting the old key while encrypted jobs exist.
- Restrict decryption to the delivery worker identity. The current application service exposes a narrow decryption method for the future worker but there is not yet a separate worker database identity.
- Configure trusted-proxy/ingress handling, production OIDC issuer and verified-email policy, and perform security review before production use.

The endpoint and outbox are foundation code, not production-ready delivery infrastructure. Section 7 remains in force.


## 8.2 Lease-based delivery dispatch and retry state machine (Phase 1.5)

Implemented foundation:

- InvitationDeliveryOutbox.claimBatch claims bounded batches per tenant using PostgreSQL row locks and SKIP LOCKED. Multiple workers can claim disjoint jobs.
- Claims have a worker ID and bounded lease. An expired lease can be reclaimed after a worker crash; stale workers cannot complete or fail a job after another worker has reclaimed it.
- Attempts are bounded by a per-row max_attempts value (default 8, database constrained to 1–20). Failures use exponential backoff starting at 30 seconds and capped at 6 hours.
- Exhausted jobs move to DEAD_LETTER; ciphertext is erased on dead-letter, successful delivery, cancellation and expiry cleanup.
- Error persistence is restricted to sanitized error codes. Provider exception messages, response bodies, tokens and invitation URLs are not stored.
- InvitationDeliverySender defines a provider-neutral port. InvitationDeliveryDispatcher invokes it outside database transactions and is disabled unless MEDHUB_INVITATION_DELIVERY_ENABLED=true.
- Dispatcher execution accepts a tenant ID only from a future trusted control-plane enumerator. No public endpoint or scheduler currently supplies tenant IDs.
- Acceptance, revocation and expiry cancel queued/in-flight outbox jobs and erase their ciphertext. Invitation tokens are one-time capabilities, so a late-arriving email cannot make a revoked or accepted invitation usable.

At-least-once delivery semantics apply. A worker can send successfully and crash before marking the row delivered; the next worker may send again. Provider adapters should use the outbox idempotency key where supported and must never log raw tokens or full acceptance URLs. Exactly-once email delivery cannot be promised.

Still outstanding: a real provider adapter and credentials, trusted tenant enumeration/control-plane worker identity, scheduling/operational deployment, provider-specific idempotency behavior, dead-letter review/replay tooling, and production monitoring. The dispatcher is deliberately disabled by default.


Encryption key rotation is supported through an active key version plus an optional previous-key ring. New outbox payloads are encrypted with the active key; decryption selects the key version stored on each row. Configure previous keys as semicolon-separated version=base64 entries and retain each version until no outbox ciphertext references it. This is application-managed key material, not KMS envelope encryption; production deployment must protect and inject all active/previous keys through a secret manager.
