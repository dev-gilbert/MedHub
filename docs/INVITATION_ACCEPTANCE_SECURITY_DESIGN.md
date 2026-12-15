# Invitation acceptance and delivery security design

## Security model

- Invitation tokens are 256-bit random URL-safe capabilities. Only SHA-256 token hashes are stored in the invitation record.
- The token-hash capability index is private. A narrowly scoped SECURITY DEFINER function resolves a supplied token hash to invitation and tenant identifiers; the API runtime cannot read or modify the private index.
- Acceptance requires an authenticated OIDC JWT with literal `email_verified: true`. The normalized verified email must match the invitation email, and identity is resolved by exact issuer + subject. Email-only identity linking is not allowed.
- The invitation row is locked during acceptance. Membership activation, stored role/facility grant, invitation consumption and audit append occur in one tenant-scoped transaction. The invitee cannot submit a tenant, role, facility, email or subject in the acceptance body.
- Invalid/expired outcomes are deliberately generic. Acceptance responses are no-store.
- Acceptance attempts are rate-limited atomically by HMAC-fingerprinted remote IP and token hash. Raw IPs and token values are not persisted in the rate-limit buckets. The API does not trust arbitrary forwarded headers.

## Delivery outbox and encryption

- Invitation creation, encrypted delivery intent and audit event are written in one transaction.
- Delivery payloads use AES-256-GCM with fresh nonces and associated data binding ciphertext to tenant, outbox and invitation IDs.
- Only ciphertext and a key-version identifier are persisted. Acceptance, revocation, expiry, successful delivery and terminal cancellation erase encrypted payloads.
- Active and previous key versions are supported for controlled rotation. Old keys must remain available while any retained outbox/dead-letter payload references them.
- The SMTP sender is a worker-profile adapter. It never logs invitation tokens or full acceptance URLs. SMTP, dispatcher and scheduler remain disabled by default.

## Worker isolation and delivery semantics

- The non-web worker uses the separate `medhub_worker` database login and does not run Flyway.
- The trusted tenant enumerator returns tenant UUIDs only. The worker cannot enumerate organizations, facilities, users, audit events or clinical records.
- Dispatch claims bounded batches using PostgreSQL `FOR UPDATE SKIP LOCKED` leases. Provider I/O occurs outside database transactions.
- Retries use bounded exponential backoff and terminal failures move to DEAD_LETTER with sanitized error codes. Operational APIs expose safe queue metrics and dead-letter summaries, and require separate read/replay/cancel permissions.
- Delivery is at-least-once. A crash after a provider accepts a message but before the worker records success may result in duplicate email. Exactly-once delivery is not promised. Provider-specific idempotency must be implemented and verified when a real provider is selected.

## Invitation link handling

The email link places the token in the URL fragment (`#invite=...`), not the query string. Fragments are not sent in HTTP requests or Referer headers. The React client extracts the token into short-lived session storage and removes it from the visible URL before beginning Keycloak sign-in. After authentication, the client posts the token in the request body to the acceptance endpoint and immediately removes the temporary value from session storage.

## Implemented controls and tests

- Private capability resolution and runtime-role access denial.
- Per-IP/per-token rate-limit thresholds and private-bucket access denial.
- AES-GCM encryption, tamper detection, key-version handling and tenant-bound associated data.
- One-time acceptance, verified-email matching, membership/role creation and invitation consumption.
- Worker-only tenant enumeration, bounded queue operations, retries, dead-letter lifecycle and authorized operations.
- SMTP sender adapter, Keycloak-authenticated portal handoff and fragment token capture tests.

## Remaining external release gates

- Configure production Keycloak with verified email, enforced MFA, HTTPS issuer, exact redirects and brute-force protection.
- Provision production SMTP credentials and a verified sender. No invitation email is sent while delivery flags remain disabled.
- Configure a trusted ingress/proxy strategy and edge/WAF rate limits. Do not blindly trust `X-Forwarded-For`.
- Inject database, HMAC and encryption keys through a managed secret store; verify key rotation and recovery.
- Deploy and supervise the isolated worker; configure provider idempotency, alerting and incident runbooks.
- Complete independent security review, penetration testing and privacy/legal approval.

Invitation infrastructure is implemented but not a production messaging service until provider setup and release gates are complete. Use synthetic data only.
