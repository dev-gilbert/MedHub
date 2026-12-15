# Security, privacy and compliance

This is an engineering baseline, not legal advice or certification. Obtain Rwanda-specific legal and regulatory review before live patient data is processed. Confirm data protection, health-sector, professional, retention, cross-border transfer and cybersecurity obligations with qualified counsel and regulators.

## Data classification
Public; internal; confidential business/staff data; restricted health data; secrets. Patient identity, clinical, diagnostic, medication, payment and insurance data are restricted. Secrets and patient payloads never belong in ordinary logs, analytics or support tickets.

## Identity
Use OIDC/OAuth 2.0, MFA for privileged users, short-lived access tokens, refresh rotation, revocation, strong recovery and periodic access certification. Deprovision departing staff immediately. Service accounts have narrow scopes. Break-glass access is time-limited, justified and reviewed.

## Authorization and tenant isolation
Deny by default. Enforce action/resource/tenant/facility scope on every request. Derive tenant from authenticated membership. Use PostgreSQL RLS and composite tenant-aware foreign keys. Protect search, reports, exports, files, cache, jobs and callbacks. Test IDOR/BOLA and cross-tenant access continuously.

## Encryption and secrets
TLS in transit; encryption at rest for database, disks, backups and object storage. Use field-level encryption/tokenization for highly sensitive identifiers where justified. Keys reside in managed KMS/HSM or equivalent, never source code. Rotate keys and credentials with audit and recovery procedures.

## Audit and provenance
Record actor, tenant, facility, action, resource, time, outcome, correlation ID and reason where needed. Audit sensitive reads, writes, exports and administration. Protect audit data against alteration. Do not duplicate full clinical payloads in audit metadata. Signed notes/results are amended with linked versions.

## Application security
Threat model and follow OWASP ASVS/API Security guidance. Validate inputs, encode output, parameterize SQL, defend CSRF/XSS/SSRF/injection/IDOR, apply CORS allowlists, CSP, rate limits and secure headers. Scan dependencies, containers and secrets. Protect branches and review changes. Pen-test before production and after material changes.

## Privacy governance
Minimize collection; document purpose and lawful basis; support access/correction/disclosure requests; manage consent where required; define retention and legal hold. Include policies for minors, guardians and sensitive records. Consent is not automatically the legal basis for every processing activity.

## Resilience
Encrypted backups, restricted backup access, point-in-time recovery where supported, defined RPO/RTO, restore drills and incident/disaster runbooks. Restore database, object storage, keys and configuration together.

## Third parties
Maintain a subprocessor register and assess data location, access, retention, breach notice, encryption, support access and exit procedures. Contracts define processing responsibilities.

## Production release gates
Privacy impact assessment where required; legal/regulatory mapping; tenant isolation tests; independent security assessment with critical findings closed; restore and incident drills; clinical workflow sign-off; training/support/downtime procedures; migration reconciliation; monitoring and alerting.


## Organization onboarding boundary (Phase 1.9)

Organization registration requires an authenticated OIDC token with a literal boolean `email_verified=true`. Only the exact onboarding POST bypasses the tenant membership filter; the OIDC resource-server chain still authenticates it. The backend calls a narrowly scoped SECURITY DEFINER database function owned by non-login `medhub_control_plane`. The function binds initial ownership to exact issuer + subject, rejects an existing suspended/deprovisioned identity, and performs all initial tenant setup atomically. Do not expose the function owner as a login or grant it to API/worker roles. Public production onboarding additionally requires edge rate limiting, abuse controls, HTTPS, MFA and production OIDC configuration.
