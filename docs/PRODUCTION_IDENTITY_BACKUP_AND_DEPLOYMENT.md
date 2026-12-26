# MedHub production identity, secrets, backup and deployment runbook

**Status:** operational runbook template. Values, accounts, keys, backup policy and hosting provider must be supplied and verified by the deploying organization. No real secrets belong in this file.

## 1. Production identity

- Create a dedicated production identity realm and production-only OIDC clients.
- Configure the exact issuer URI and API audience. Verify issuer, audience, signature, expiry and authorized algorithms.
- Browser client uses Authorization Code with PKCE (S256); no implicit flow and no client secret in browser code.
- Enforce MFA for administrators, finance, clinical governance and privileged support. Require MFA for all users where facility policy permits.
- Configure password/account recovery, verified email, session expiry, refresh-token rotation and logout/revocation.
- Disable test users, demo credentials and local development identity in production.
- Review membership and facility assignments at onboarding, role change, transfer and termination.
- Break-glass access must be named, time-bound, approved, alerted and reviewed after use.

Record issuer, realm/client IDs (not secrets), MFA policy, session policy, recovery process, reviewer and verification date in the deployment evidence register.

## 2. Secret inventory and custody

| Secret | Runtime consumer | Required control |
|---|---|---|
| API database credential | API | Restricted app role; rotation |
| Migration credential | Deployment job only | DDL role; not mounted in API runtime |
| Worker database credential | Worker | Minimum worker grants |
| OIDC client configuration | Identity/API/web | Public client config only in browser |
| Invitation HMAC key | API | High entropy; versioned rotation |
| Invitation encryption key | API/worker | Managed key custody; previous-key rotation window |
| SMTP credential | Worker | Restricted sender account |
| Backup encryption key | Backup platform | Separate custody and recovery |
| TLS private key | Ingress/load balancer | Managed certificate and renewal |

Use a managed secret manager or orchestrator secrets. Inject at runtime. Do not store real secrets in GitHub Actions variables when a federated secret-manager integration is available. Never reuse the example key/defaults from `.env.example`, local compose, CI or documentation.

Before deployment:
- Generate independent high-entropy values for every environment and purpose.
- Record secret owner, creation date, rotation period, rotation procedure and revocation procedure.
- Verify no secret appears in repository history, frontend assets, image layers or logs.
- Rotate any credential suspected of exposure; do not merely delete its current file.

## 3. Database

- Use a supported managed PostgreSQL release.
- Enforce TLS certificate and hostname verification.
- Restrict database ingress to application, worker, migration and approved operations networks.
- Use distinct non-superuser API, worker and migration roles.
- Confirm runtime roles cannot bypass RLS or assume migration/admin roles.
- Enable encrypted storage and encrypted backups.
- Set connection limits, statement/idle transaction timeouts and resource alerts.
- Apply migrations in a controlled deployment stage and verify migration history.
- Do not allow application startup to run migrations using a broad administrator credential.

## 4. Backup and recovery

The service owner must approve numeric Recovery Point Objective (RPO) and Recovery Time Objective (RTO) values before go-live.

Minimum runbook:
1. Configure automated base backups and continuous WAL archiving/PITR with retention approved by the data owner.
2. Encrypt backup objects and restrict delete/restore privileges.
3. Alert on failed, delayed or incomplete backups.
4. Maintain a backup inventory and retention/expiry policy.
5. Restore to a new isolated database using the documented recovery keys.
6. Verify PostgreSQL starts, expected migrations exist, row counts reconcile, constraints are valid and RLS is enabled/forced on tenant tables.
7. Run application smoke tests and verify audit events, patient access boundaries and financial reconciliation.
8. Record start/end time, restore point, achieved data loss, elapsed recovery time, discrepancies and reviewer.
9. Destroy the temporary restore environment securely after approval.

A backup job reporting success is not proof of recoverability. Restore drill evidence is mandatory.

## 5. Monitoring and incident response

Monitor and alert on:
- API liveness/readiness, request rate, latency and 5xx rate.
- Database connection saturation, locks, replication/PITR lag and storage.
- Authentication failures, MFA failures, privileged role changes and unusual access denials.
- Tenant/facility authorization failures.
- Queue backlog, outbox pending/retry/dead-letter counts, worker heartbeat and stale claims.
- Payment/refund failures, reconciliation discrepancies and receipt sequence anomalies.
- Backup age/failure and restore-drill expiry.
- Certificate expiry, image vulnerabilities and dependency/security alerts.

Logs must be structured, access-controlled and PHI-minimized. Do not log note bodies, patient identifiers, tokens, passwords, connection strings, export files or signed URLs. Use correlation IDs for tracing.

Maintain named on-call owners, escalation contacts, incident severity definitions, evidence preservation steps, breach assessment and legally reviewed notification procedures. Test the incident process before go-live.

## 6. Deployment controls

1. Build immutable API and frontend images from the reviewed release SHA.
2. Generate an SBOM and scan dependencies and images.
3. Pin image versions/digests; do not deploy floating tags.
4. Validate production Compose/ingress configuration with environment-specific non-secret placeholders in CI.
5. Provision identity, secrets, database, storage, monitoring and TLS before deploying application workloads.
6. Apply backward-compatible database migrations with a reviewed rollback/forward-fix plan.
7. Deploy API and worker with least-privilege credentials.
8. Deploy frontend with the production public OIDC configuration.
9. Verify TLS, security headers, CORS/CSP, readiness and liveness.
10. Run smoke tests using synthetic test accounts and data.
11. Verify metrics, alert delivery, backups and audit trail.
12. Obtain release manager and facility go-live approval before admitting real data.

Do not expose management endpoints or Prometheus directly to the public internet. Restrict operations access through private networking or authenticated administrative access.

## 7. Evidence register

| Control | Evidence reference | Owner | Verified by | Date | Result |
|---|---|---|---|---|---|
| Production OIDC issuer/client | | | | | NOT VERIFIED |
| MFA and recovery | | | | | NOT VERIFIED |
| API/worker/migration role separation | | | | | NOT VERIFIED |
| Secret-manager injection and rotation | | | | | NOT VERIFIED |
| TLS and ingress hardening | | | | | NOT VERIFIED |
| Database encryption and RLS | | | | | NOT VERIFIED |
| Backup/PITR policy | | | | | NOT VERIFIED |
| Restore drill against approved RPO/RTO | | | | | NOT VERIFIED |
| Monitoring and alert routing | | | | | NOT VERIFIED |
| Incident response exercise | | | | | NOT VERIFIED |
| Image/SBOM/dependency scans | | | | | NOT VERIFIED |
| Legal/privacy/hosting review | | | | | NOT VERIFIED |
| Facility go-live approval | | | | | NOT VERIFIED |

## 8. Go-live stop conditions

Do not enable production patient registration or clinical use if any of these remain true:
- Example/default credentials or development identity are active.
- MFA or account deprovisioning is not verified.
- Backups have not been restored successfully.
- RPO/RTO are not approved.
- Monitoring and alert routing are not tested.
- Independent security/privacy or local regulatory review is incomplete.
- Clinical governance, finance and facility leadership have not signed.
- Critical/high defects remain open.
