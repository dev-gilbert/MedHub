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
- Tenant selection is checked against active membership and transaction-local PostgreSQL RLS context is applied by the custom transaction manager. Role/permission enforcement and broader cross-tenant integration tests remain outstanding.
- The first SQL migration is a starting schema, not a final approved clinical data model.
- The local database uses separate convenience credentials. Production must use managed secrets and separate least-privilege migration/runtime roles; the runtime role must not own RLS-protected tables or have BYPASSRLS.
- Do not enter real patient information. Use synthetic test records only.
