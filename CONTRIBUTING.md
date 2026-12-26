# Contributing to MedHub

MedHub handles highly sensitive health information. Correctness, privacy, security and traceability take priority over speed.

## Before changing code
1. Read the relevant product, architecture, module and security documents in `docs/`.
2. Check existing decisions in `docs/adr/`. Propose a new Architecture Decision Record (ADR) for material changes.
3. Keep changes focused. Prefer a complete, tested vertical slice over placeholder modules.
4. Use synthetic data only. Never commit patient data, credentials, tokens or production exports.

## Branches and pull requests
- Branch prefixes: `feature/`, `fix/`, `docs/`, `chore/`, `security/`.
- Use descriptive, imperative commit messages.
- Open a pull request against `main`; explain purpose, risks, migration impact and test evidence.
- Require review for changes affecting authorization, tenancy, clinical records, billing, migrations or integrations.
- Do not merge with failing checks or unresolved critical/high security findings.

## Quality requirements
- Backend: formatting, unit/integration tests, validation and migration review.
- Frontend: lint, type-check, tests and accessible interaction states.
- Data access: tenant context must be explicit and fail closed. Never trust a tenant ID supplied only by the browser.
- Sensitive operations: enforce permission checks server-side and emit audit events.
- Database changes: forward migrations, tenant-aware constraints and rollback/recovery notes.
- External events: timeouts, signature verification, idempotency and reconciliation.

## Local development
See `README.md` and `docs/TESTING_AND_DEPLOYMENT.md`. Do not point local development at a production database.
