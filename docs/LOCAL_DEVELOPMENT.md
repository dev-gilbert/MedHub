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

The Compose database is disposable local development infrastructure. Its credentials are not suitable for shared, staging or production environments.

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
- OIDC login, MFA, tenant-resolution, tenant-aware request context, authorization policies and the audit application service are not implemented yet.
- The first SQL migration is a starting schema, not a final approved clinical data model.
- The local database uses a convenience credential. Production must use separate least-privilege migration and runtime roles; the runtime role must not own RLS-protected tables or have BYPASSRLS.
- Do not enter real patient information. Use synthetic test records only.
