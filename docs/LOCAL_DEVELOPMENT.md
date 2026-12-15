# Local development

## Prerequisites
- Git
- Java 21 JDK
- Maven 3.9+
- Node.js 22 and npm
- Docker Engine with the Compose plugin

Check versions:

```bash
java -version
mvn -version
node --version
npm --version
docker compose version
```

## Start PostgreSQL

From the repository root:

```bash
docker compose up -d postgres
docker compose ps
```

The Compose database creates separate local roles on first initialization:
- `medhub_migrator`: Flyway schema owner and migration identity.
- `medhub_app`: restricted public API runtime identity.
- `medhub_worker`: restricted invitation-delivery worker identity.
- `medhub_control_plane`: non-login, narrowly privileged function owner used only to enumerate eligible invitation-work tenant IDs.

The control-plane role has RLS bypass, but it is NOLOGIN and receives only column-level SELECT on invitation and outbox scheduling fields. The worker can execute one function that returns tenant UUIDs and has column-scoped SELECT/UPDATE privileges on invitation and outbox tables only. It has no access to organizations, facilities, users, audit records or clinical tables. The API role cannot execute the enumeration function.

These credentials are disposable local-only values and are not suitable for shared, staging or production environments.

If you created the database volume before these roles were added, recreate this disposable local database once:

```bash
docker compose down -v
docker compose up -d postgres
docker compose ps
```

**Warning:** `docker compose down -v` deletes the local PostgreSQL volume and all data in it. Use it only when the volume contains disposable development data.

## Start the backend

In a terminal:

```bash
cd backend
mvn spring-boot:run
```

Flyway applies versioned migrations during startup. The API listens on port 8080 by default.

Check the API:

```bash
curl http://localhost:8080/api/v1/system/health
curl http://localhost:8080/actuator/health
```

## Start the frontend

In another terminal:

```bash
cd frontend
npm install
npm run dev
```

Open http://localhost:5173. Requests under `/api` are proxied to the backend. Set `API_PROXY_TARGET` if the backend is running elsewhere.

## Run quality checks

Backend:

```bash
cd backend
mvn --batch-mode verify
```

Frontend:

```bash
cd frontend
npm run lint
npm run typecheck
npm test
npm run build
```

## Important limitations
- This is an engineering scaffold, not a usable or production-ready HIMS.
- Keycloak is included for local development. The local Keycloak realm configures TOTP policy and requires new users to enroll an authenticator. Production must use a separately hardened Keycloak realm with HTTPS issuer, exact redirect URIs, API audience, verified email, enforced MFA, brute-force protection, backup/restore and restricted administration. Without a configured OIDC issuer, protected API routes fail closed.
- Tenant selection is checked against active membership and transaction-local PostgreSQL RLS context is applied by the custom transaction manager. Database-backed role/permission checks, organization/facility administration endpoints and append-only audit foundations exist. Facility-scope and cross-tenant integration tests cover the current platform authorization boundary; broader clinical authorization tests belong to later clinical modules.
- Invitation acceptance requires a real OIDC issuer, a verified email claim and a one-time token. The API runtime role resolves token hashes through a narrowly scoped function and cannot directly read the private capability or rate-limit tables.
- Configure `MEDHUB_INVITATION_RATE_LIMIT_HMAC_SECRET` with a random secret of at least 32 characters outside local development. Rotate it through the deployment secret manager. The example fallback is for local development only.
- The acceptance endpoint rate-limits by HMAC-fingerprinted remote IP and token hash (defaults: 30 attempts per IP and 5 per token per 15 minutes). `HttpServletRequest.getRemoteAddr()` is used; do not blindly trust caller-supplied forwarding headers. Configure an ingress/WAF rate limit and a trusted-proxy strategy for deployments behind a reverse proxy.
- The first SQL migration is a starting schema, not a final approved clinical data model.
- Production must use managed secrets and separate least-privilege migration, API and worker identities. The public API runtime role must not own RLS-protected tables or have BYPASSRLS.
- Do not enter real patient information. Use synthetic test records only.

## Invitation delivery encryption

Local development uses the example AES-256 key in application.yml. Override it with `MEDHUB_INVITATION_DELIVERY_ENCRYPTION_KEY_BASE64`, which must be Base64 encoding of exactly 32 random bytes. Set `MEDHUB_INVITATION_DELIVERY_ENCRYPTION_KEY_VERSION` to a stable key identifier such as local-v1. Never use the example key outside disposable local development.

Generate a deployment key with:

```bash
openssl rand -base64 32
```

Store it in the deployment secret manager, not in Git, container images, application logs or a checked-in .env file. During key rotation, keep old key versions available until all outbox ciphertext encrypted with them has been delivered or erased.

## Invitation delivery worker boundary

The trusted tenant enumerator is a database function executable only by `medhub_worker`. It returns tenant UUIDs only, with a hard maximum batch size of 100. It selects tenants with due/reclaimable invitation deliveries or expired pending invitations. It never returns invitation IDs, recipient addresses, tokens or ciphertext.

Run the worker as a separate process/deployment using the same application artifact but a distinct database connection identity. Set `DATABASE_USERNAME=medhub_worker` and `DATABASE_PASSWORD` from the worker secret store. Do not use these credentials in the public API deployment. The worker database role is intentionally limited to invitation/outbox tables and the tenant-enumeration function.

The worker runtime now includes a non-web Spring profile, a disabled-by-default polling scheduler, bounded tenant polling and per-tenant expiry cleanup. The worker profile automatically selects the `medhub_worker` database credentials and disables Flyway, so the worker cannot run schema migrations. Scheduling requires both `MEDHUB_INVITATION_WORKER_SCHEDULER_ENABLED=true` and `MEDHUB_INVITATION_DELIVERY_ENABLED=true`; the worker includes an SMTP `InvitationDeliverySender` adapter. SMTP credentials and a verified sender must be configured before enabling it. Keep both settings false until a provider adapter, production secrets and the worker deployment have been reviewed.

To start the isolated worker process for local diagnostics (polling remains disabled):

```bash
cd backend
SPRING_PROFILES_ACTIVE=worker mvn spring-boot:run
```

The worker profile is non-web, uses the worker database login by default and does not run Flyway. Do not set the worker credentials in the public API deployment. Once a sender adapter exists, enable both scheduler and delivery flags only in the dedicated worker deployment. The scheduler polls at a configurable fixed delay (default 5 seconds), processes at most 50 tenant IDs per poll and up to 25 deliveries per tenant batch, and isolates tenant failures so one failing tenant does not stop later tenants in the same poll. Each tenant's expired invitations and associated encrypted outbox payloads are cleaned up under that tenant's transaction context.

Still outstanding: production SMTP credentials and sender verification, production worker supervision, alert rules/receivers, distributed trace export, provider-specific idempotency and provider-specific recovery runbooks.

The dispatcher is not exposed as a public API. A worker must obtain tenant IDs only through the trusted enumerator, establish and clear TenantContext for each tenant, claim bounded work with PostgreSQL SKIP LOCKED leases, perform provider I/O outside database transactions, then record delivery or retry state.

Retries use bounded exponential backoff (30 seconds initially, capped at 6 hours) and a default maximum of eight attempts. Delivery is at-least-once: a provider may receive duplicate sends if a worker crashes after sending but before recording success. Use the outbox idempotency key where the provider supports it. Never log raw invitation tokens, full acceptance URLs, provider response bodies or exception messages.

For key rotation, set `MEDHUB_INVITATION_DELIVERY_ENCRYPTION_KEY_BASE64` and `MEDHUB_INVITATION_DELIVERY_ENCRYPTION_KEY_VERSION` to the new active key, and retain old decryption keys in `MEDHUB_INVITATION_DELIVERY_PREVIOUS_KEYS` using semicolon-separated version=base64 entries. Remove an old key only after confirming no retained outbox ciphertext references that version. The previous-key setting must be injected through the secret manager in deployed environments.

## Invitation delivery operations (Phase 1.8)

The tenant-authenticated API exposes operational views under `/api/v1/operations/invitation-delivery`:

- `GET /health`: queue counts (pending, processing, retry, dead-letter, delivered, cancelled), average/maximum successful delivery latency, top safe failure codes and worker heartbeat status.
- `GET /dead-letters?limit=50`: bounded dead-letter inspection. The response deliberately excludes recipient addresses, invitation tokens, ciphertext, provider response bodies and exception messages.
- `POST /dead-letters/{id}/replay`: requires `invitation.delivery.replay`. Replay is allowed only when the invitation remains PENDING and unexpired and encrypted payload is retained. It resets the attempt counter and queues an immediate retry.
- `POST /{id}/cancel`: requires `invitation.delivery.cancel`. Cancellation erases encrypted payload and clears any lease. A provider call already in flight cannot be recalled; the dispatcher must still treat invitation state as authoritative before recording success.

Queue inspection requires `invitation.operations.read`. Grant these permissions only to designated operational roles. Replay and cancellation are separate permissions. Every replay/cancellation attempt is appended to the tenant audit log with a safe reason code and outbox identifier, never the token or recipient.

Dead-letter payloads remain AES-GCM encrypted and bound to tenant/outbox/invitation identifiers so authorized replay is possible. They are not exposed by operational endpoints. Expiry, cancellation, successful delivery and invitation acceptance erase the ciphertext. Keep encryption keys available for all retained ciphertext versions; key retirement must account for dead-letter records too.

The worker writes a tenant-scoped heartbeat while processing a tenant returned by the trusted work enumerator. A worker is reported stale only when the tenant has due/reclaimable work and its latest heartbeat is absent or older than 30 seconds. This is a tenant-work heartbeat, not proof that a worker process is globally dead: when a tenant has no eligible work, no heartbeat is written for that tenant. Queue age and worker heartbeat data are available through the health endpoint; external alerting/metrics export still needs deployment integration.

Suggested operational response:
1. Inspect queue health and the safe failure-code breakdown.
2. Review the dead-letter's invitation expiry and attempts. Do not request or expose the original token.
3. Resolve the provider/configuration cause before replaying.
4. Replay only while the invitation is still pending and unexpired; otherwise cancel and issue a new invitation through the normal authorized flow.
5. Confirm the item leaves DEAD_LETTER and reaches DELIVERED or a new safe failure state.
6. Record incident context outside sensitive payloads and verify that no recipient/token/provider response was copied into logs.

Delivery remains at-least-once. A crash after provider acceptance but before the database success update can result in duplicate delivery. Provider idempotency must be implemented and tested by the eventual sender adapter. These operations do not activate a sender or enable the worker by default.


## Keycloak and administrator email

The frontend uses the Keycloak browser client with Authorization Code + PKCE S256. It does not contain a client secret or use the password grant. The local SMTP invitation adapter is worker-only and disabled by default. See docs/PHASE_1_10_IDENTITY_AND_ADMIN_PORTAL.md for provider configuration and production security gates.


## Platform observability baseline

The API serves its public REST API on port 8080 and its management listener on port 9090. The management listener binds to 127.0.0.1 by default for local development. It exposes health/readiness/liveness and Prometheus metrics. In production Compose, the management listener binds to the container network only and is not routed through public Nginx ingress.

Run the optional Prometheus scraper with `docker compose -f compose.production.yml --profile observability up -d prometheus`. Prometheus binds to 127.0.0.1:9091 on the host by default. See `infra/observability/README.md`. Spring Boot emits structured Logstash JSON console logs. Central log retention, alert rules/receivers, distributed tracing export and on-call ownership remain deployment responsibilities.
