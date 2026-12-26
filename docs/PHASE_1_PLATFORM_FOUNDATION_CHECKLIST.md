# Phase 1: platform foundation checklist

**Repository:** `dev-gilbert/MedHub`  
**Working branch:** `phase-1/platform-foundation`  
**Purpose:** establish a secure, testable multi-tenant platform before patient/clinical workflows are introduced.

Legend: **✓** implemented and covered by repository checks; **✗** incomplete or requires an external/manual production action. A checked code/configuration item does not imply production approval.

## 1. Repository conventions and engineering workflow

- [x] ✓ Repository README and product direction established.
- [x] ✓ Contribution guidance, editor configuration, ignore rules and consistent project layout.
- [x] ✓ Architecture decisions documented for modular monolith and tenant context/RLS.
- [x] ✓ One maintained Phase 1 branch and draft PR review workflow.
- [x] ✓ GitHub Actions CI for backend, frontend and PostgreSQL-backed integration tests.
- [x] ✓ CI builds backend and frontend container images.
- [x] ✓ CI validates local and production Docker Compose configuration.
- [x] ✓ CI validates the Keycloak PKCE/TOTP realm configuration.
- [ ] ✗ Frontend `package-lock.json` is not committed; CI currently resolves dependency ranges during `npm install`.
- [ ] ✗ Branch protection / required status checks must be enabled and verified in repository settings.

## 2. Backend and frontend scaffolding

- [x] ✓ Java 21 / Spring Boot backend application.
- [x] ✓ React / TypeScript / Vite browser application.
- [x] ✓ Versioned REST API and health endpoints.
- [x] ✓ Request validation and centralized administration error handling.
- [x] ✓ Frontend lint, type-check, unit test and production build commands.
- [x] ✓ Backend and frontend Dockerfiles.
- [ ] ✗ Accessibility review and browser compatibility smoke tests across supported devices/browsers.

## 3. PostgreSQL schema and database roles

- [x] ✓ Ordered Flyway migrations for platform, identity, RBAC, audit, invitation, worker and organization setup.
- [x] ✓ Tenant-aware composite foreign keys and uniqueness constraints for facility, department and service-point data.
- [x] ✓ Forced PostgreSQL RLS on tenant-owned platform tables.
- [x] ✓ Separate migration, API runtime and worker database identities.
- [x] ✓ Runtime API role is non-owner, non-superuser and does not have BYPASSRLS.
- [x] ✓ Narrow NOLOGIN control-plane role and SECURITY DEFINER capabilities.
- [x] ✓ Worker cannot read organizations, facilities, user records, audit events or clinical tables.
- [x] ✓ CI runs Flyway migrations and integration tests against PostgreSQL 17.
- [ ] ✗ Production managed database, network policy, encrypted backups and point-in-time recovery must be provisioned and tested.

## 4. Tenant-aware access and isolation

- [x] ✓ OIDC issuer + subject identity mapping; email is not used as the stable identity key.
- [x] ✓ Untrusted tenant selector is checked against active organization membership.
- [x] ✓ Tenant context is cleared in request cleanup.
- [x] ✓ Transaction-local PostgreSQL tenant setting is applied for Spring-managed transactions.
- [x] ✓ Missing tenant context fails closed under RLS.
- [x] ✓ Cross-tenant SELECTs return no rows and cross-tenant writes are rejected in PostgreSQL integration tests.
- [x] ✓ Facility-scoped role permissions are denied for unrelated facilities.
- [x] ✓ Background worker enumerates tenant IDs through a restricted database capability and establishes tenant context per tenant.
- [ ] ✗ Broader concurrency, rollback, pool-reuse and adversarial tenant-isolation testing must be completed before production.

## 5. OIDC identity and MFA

- [x] ✓ Keycloak local realm and browser client.
- [x] ✓ Browser Authorization Code flow with PKCE S256; no client secret in the SPA.
- [x] ✓ API validates JWT signature, exact issuer and required audience.
- [x] ✓ Protected API routes fail closed when no OIDC issuer is configured.
- [x] ✓ Organization onboarding and invitation acceptance require literal `email_verified: true`.
- [x] ✓ Local Keycloak realm defines TOTP policy and a default required TOTP enrollment action for newly created users.
- [x] ✓ CI checks the Keycloak PKCE and TOTP realm configuration.
- [ ] ✗ Fresh Keycloak realm import, real browser login, TOTP enrollment and token refresh/logout smoke test.
- [ ] ✗ Production Keycloak realm, HTTPS issuer, exact redirect URI/web origins, enforced MFA, brute-force controls, password policy, administrator separation and tested realm backup/restore.

## 6. Organization and facility onboarding

- [x] ✓ Verified OIDC identity can register an organization through a narrowly scoped onboarding capability.
- [x] ✓ First facility is provisioned atomically with the organization.
- [x] ✓ Initial organization owner and organization-scoped owner role are created.
- [x] ✓ Facility administrator role template is created.
- [x] ✓ Default General Services department and Reception service point are created.
- [x] ✓ Additional branches/facilities can be created.
- [x] ✓ Facilities, departments and service points can be activated/deactivated; the organization must retain at least one active facility.
- [x] ✓ Organization overview and facility/department/service-point workspace in React.
- [x] ✓ Browser onboarding wizard and Keycloak sign-in screen.
- [x] ✓ Authenticated organization discovery and workspace switching before tenant selection; database function is identity-scoped and exposes only safe organization labels.
- [x] ✓ Facility administrator portal is restricted to assigned branches; organization-wide branch creation and membership suspension controls are hidden and backend-denied.
- [ ] ✗ Browser-based onboarding must be exercised end-to-end against a freshly imported Keycloak realm.
- [ ] ✗ Organization legal/contact profile editing and facility profile editing are not included in this Phase 1 slice.

## 7. Role-based access control

- [x] ✓ Global permission catalog and tenant role/permission/assignment schema.
- [x] ✓ Organization-owner and facility-administrator role templates.
- [x] ✓ Database-backed permission evaluator for organization and facility scope.
- [x] ✓ Facility-scoped role assignments require facility membership.
- [x] ✓ Invitation role grants are selected by the inviter, not the invitee.
- [x] ✓ Inviter must hold the permissions granted by the target role.
- [x] ✓ Invitation acceptance creates only the stored role/facility assignment.
- [x] ✓ Organization-wide member listing and membership suspension/restoration with final-owner protection.
- [x] ✓ Facility administrators receive a facility-filtered role catalog, member list and invitation history; facility-scoped invitation revocation is enforced.
- [x] ✓ Self-suspension is blocked; revoked memberships cannot be reactivated through the admin endpoint.
- [x] ✓ Organization membership updates serialize on the organization row to protect the final active owner.
- [x] ✓ Integration coverage for facility-scope authorization and owner continuity.
- [ ] ✗ Custom role authoring and granular permission editing UI are deferred; Phase 1 uses approved role templates.

## 8. Audit pipeline

- [x] ✓ Tenant-scoped audit event service attributes actions to exact authenticated OIDC identity.
- [x] ✓ Append-only audit events enforced at the database layer.
- [x] ✓ Runtime role cannot update/delete audit events.
- [x] ✓ Onboarding, facility/department/service-point administration and membership changes are audited.
- [x] ✓ Audit metadata is minimized and excludes invitation secrets and clinical payloads.
- [ ] ✗ Independent audit-retention policy, archive integrity, privileged audit review workflow and incident/legal retention approval.

## 9. Secrets and cryptographic controls

- [x] ✓ Local-only example credentials clearly separated from production settings.
- [x] ✓ Production profile requires invitation encryption and rate-limit HMAC secrets.
- [x] ✓ Invitation tokens are random, stored as hashes and compared in constant time.
- [x] ✓ Invitation links carry the token in the URL fragment, are stripped before OIDC redirect, and have backend/frontend tests.
- [x] ✓ Invitation delivery payloads are encrypted with AES-256-GCM and tenant-bound associated data.
- [x] ✓ Encryption key versioning and previous-key rotation support.
- [x] ✓ Production Compose requires external secret values rather than checked-in production secrets.
- [ ] ✗ Connect a managed secret manager and inject production secrets at runtime; perform access review and rotation drill.
- [ ] ✗ Production SMTP provider account, verified sender and credentials; email delivery intentionally remains disabled until configured and approved.

## 10. Observability and operations

- [x] ✓ Separate management listener, loopback-bound locally and private-network-only in production Compose.
- [x] ✓ Liveness and readiness health groups; readiness includes database health.
- [x] ✓ Health details are not exposed.
- [x] ✓ Prometheus registry and HTTP/JVM/datasource metrics endpoint.
- [x] ✓ Optional Prometheus scraper configuration and deployment profile.
- [x] ✓ Structured Logstash JSON console logging.
- [x] ✓ Invitation queue health, safe failure telemetry, dead-letter inspection/replay/cancel and worker heartbeat operations.
- [ ] ✗ Production alert rules, alert receivers, SLOs, central log retention/forwarding and on-call ownership.
- [ ] ✗ Distributed trace exporter and managed OpenTelemetry collector/backend.
- [ ] ✗ Monitoring access, retention, backup and incident-response exercise in the target production environment.

## 11. Ingress and deployment foundation

- [x] ✓ Local Docker Compose for PostgreSQL and Keycloak.
- [x] ✓ Production Compose template for API, worker, web and ingress.
- [x] ✓ Nginx request limits, connection limits, request-size limit and security headers.
- [x] ✓ Public ingress does not proxy the management listener.
- [x] ✓ Production Compose exposes management metrics only to the private service network.
- [x] ✓ Prometheus host binding is loopback-only by default.
- [ ] ✗ Production DNS, TLS certificates, load balancer, trusted proxy policy, WAF/bot controls and firewall rules.
- [ ] ✗ Production deployment execution, process supervision, rolling upgrade/rollback and database migration runbook.
- [ ] ✗ Disaster recovery, backup restoration and service recovery drills.

## 12. Phase 1 exit criteria

- [x] ✓ Automated onboarding integration test provisions an organization, first facility, owner, roles and default work locations.
- [x] ✓ Negative test rejects an unverified identity before provisioning.
- [x] ✓ Negative PostgreSQL RLS tests prove tenantless and cross-tenant writes are rejected and cross-tenant reads are hidden.
- [x] ✓ Authorization integration test proves facility-scoped access does not extend to another facility.
- [ ] ✗ Real Keycloak browser sign-in + TOTP + onboarding smoke test remains to be performed.
- [ ] ✗ Production security review, privacy/legal review, hosting approval and operational readiness sign-off remain external release gates.

## Current decision

**Code-level Phase 1 foundation:** substantially implemented. The automated exit tests are present and run in CI.  
**Production-ready Phase 1:** not complete until the unchecked identity smoke test and external deployment/security gates are completed.

Use synthetic data only. Do not process live patient information during this phase. The presence of a checked implementation item is not a certification of regulatory compliance or clinical safety.
