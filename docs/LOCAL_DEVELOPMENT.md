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

The Compose database creates separate `medhub_migrator` and `medhub_app` roles on first initialization. Flyway uses the migration role; the API uses the non-owner runtime role so PostgreSQL RLS is exercised. These credentials are disposable local-only values and are not suitable for shared, staging or production environments.

If you created the database volume before the separate roles were added, recreate this disposable local database once:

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
- OIDC JWT validation is enabled only after an issuer is configured. Without an issuer, non-health API routes are denied. A real identity provider, MFA policy, user provisioning and tenant membership records still need to be configured.
- Tenant selection is checked against active membership and transaction-local PostgreSQL RLS context is applied by the custom transaction manager. Database-backed role/permission checks and append-only audit foundations exist; protected administration endpoints and broader clinical authorization tests remain outstanding.\n- Invitation acceptance is available only when a real OIDC issuer is configured. It requires a verified email claim and a one-time token. The runtime role resolves token hashes through a narrowly scoped database function and cannot directly read the private capability or rate-limit tables.\n- Configure `MEDHUB_INVITATION_RATE_LIMIT_HMAC_SECRET` with a random secret of at least 32 characters outside local development. Rotate it through the deployment secret manager. The example fallback is for local development only.\n- The acceptance endpoint rate-limits by HMAC-fingerprinted remote IP and token hash (defaults: 30 attempts per IP and 5 per token per 15 minutes). `HttpServletRequest.getRemoteAddr()` is used; do not blindly trust caller-supplied forwarding headers. Configure an ingress/WAF rate limit and a trusted-proxy strategy for deployments behind a reverse proxy.
- The first SQL migration is a starting schema, not a final approved clinical data model.
- The local database uses separate convenience credentials. Production must use managed secrets and separate least-privilege migration/runtime roles; the runtime role must not own RLS-protected tables or have BYPASSRLS.
- Do not enter real patient information. Use synthetic test records only.


## Invitation delivery encryption

Local development uses the example AES-256 key in application.yml. You can override it with MEDHUB_INVITATION_DELIVERY_ENCRYPTION_KEY_BASE64, which must be Base64 encoding of exactly 32 random bytes. Set MEDHUB_INVITATION_DELIVERY_ENCRYPTION_KEY_VERSION to a stable key identifier such as local-v1. Never use the example key outside disposable local development.

Generate a deployment key with:

```bash
openssl rand -base64 32
```

Store it in the deployment secret manager, not in Git, container images, application logs or a checked-in .env file. During key rotation, keep old key versions available until all outbox ciphertext encrypted with them has been delivered or erased. The outbox currently persists encrypted delivery intent only; no email/SMS sender or background dispatcher is active yet.


## Invitation delivery dispatcher

Delivery is disabled by default. Keep MEDHUB_INVITATION_DELIVERY_ENABLED=false until a reviewed sender adapter, provider credentials and a trusted worker deployment exist. Enabling it without an InvitationDeliverySender implementation will prevent application startup.

The dispatcher is intentionally not exposed as a public API. Its tenant ID must come from a trusted control-plane enumerator; do not accept tenant IDs from user requests or an untrusted queue message. Each dispatch batch establishes and clears TenantContext, claims work with a bounded lease, performs provider I/O outside database transactions, then records delivery or retry state.

Retries use bounded exponential backoff (30 seconds initially, capped at 6 hours) and a default maximum of eight attempts. A provider may receive duplicate sends if a worker crashes after sending but before recording success. Use the outbox idempotency key where the provider supports it. Do not log raw invitation tokens, full acceptance URLs, provider response bodies or exception messages.


For key rotation, set MEDHUB_INVITATION_DELIVERY_ENCRYPTION_KEY_BASE64 and MEDHUB_INVITATION_DELIVERY_ENCRYPTION_KEY_VERSION to the new active key, and retain old decryption keys in MEDHUB_INVITATION_DELIVERY_PREVIOUS_KEYS using semicolon-separated version=base64 entries. For example: key-v1=OLD_BASE64;key-v2=ANOTHER_OLD_BASE64. New payloads use only the active key; old jobs remain decryptable by their recorded key version. Remove an old key only after confirming no retained outbox ciphertext references that version. The previous-key setting is optional and must itself be injected through the secret manager in deployed environments.
