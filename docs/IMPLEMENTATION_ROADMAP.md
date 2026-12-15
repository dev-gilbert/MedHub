# Implementation roadmap

## Delivery strategy
Build a vertical slice and validate it before broadening. MVP is one safe outpatient journey, not a set of empty module menus. Timelines depend on team capacity, facility stakeholder access and integration contracts.

## Phase 0: discovery
Interview and observe facility workflows; map Rwanda legal/regulatory and data residency requirements; create clinical safety and privacy risk registers; confirm customer personas, hosting, connectivity, integrations, terminology licensing, support model and MVP. Exit when high-risk assumptions have owners and mitigations.

## Phase 1: platform foundation
Repository conventions, CI, backend/frontend scaffolding, PostgreSQL migrations, tenant-aware access, OIDC/MFA, organization/facility setup, RBAC, audit pipeline, secrets, observability and tenant-isolation tests. Exit when tenant onboarding works and negative isolation tests pass.

## Phase 2: outpatient MVP
Patient search/registration and duplicate review; appointments/walk-ins/queues; triage observations; encounter and clinical notes; diagnoses; service catalog and orders; billing/invoices; configurable prepaid/postpaid policy; manual payment capture and one gateway only after partner contract access; receipts, follow-up and basic reports. Exit after end-to-end UAT, reconciliation and security gates.

## Phase 3: diagnostics and medication
Laboratory worklists, specimen lifecycle, verified results, pharmacy catalog, prescription review, dispensing, stock ledger, lot/expiry and analyzer/supplier integrations. Exit after clinical traceability and inventory reconciliation validation.

## Phase 4: inpatient and advanced operations
Admission/discharge/transfer, bed management, nursing, medication administration, imaging/PACS, insurance claims, procurement, HR integrations and advanced reporting. Exit after ward simulation, UAT and downtime validation.

## Phase 5: ecosystem and scale
Patient portal, FHIR/HL7 profiles, RMS/national integrations, mobile-first workflows, carefully scoped offline mode, telehealth, advanced analytics and dedicated-tenant deployment options.

## First engineering sequence
1. Inspect repository and establish contribution/ADR process.
2. Add Java build, health endpoint, profiles and migration tool.
3. Add React shell, routing, lint/type checks and tests.
4. Add tenant/facility schema and synthetic seed tenant.
5. Add OIDC, membership and permission enforcement.
6. Add durable audit events.
7. Implement tenant-safe patient search/registration.
8. Implement appointment, queue and thin encounter workflow.
9. Add end-to-end outpatient tests.
10. Conduct stakeholder workflow review before expansion.

## Definition of done
Document behavior and edge cases; enforce tenant/authorization; implement validation, audit and provenance; pass tests; check accessibility; add safe observability; review migrations; update runbooks/docs; obtain clinical owner approval where care is affected.

## Launch checklist
Customer/data processing agreements; approved hosting/data location; tenant setup; least-privilege staff access; migration reconciliation; training; patient communication; support; downtime and recovery; tested backups; security assessment; privacy and clinical sign-off; integration monitoring; incident contacts; go-live decision record.

## Phase 1 engineering status (15 December 2026)

The Phase 1 implementation is maintained on `phase-1/platform-foundation`. The code-level foundation now includes repository conventions and CI, Java/React scaffolding, PostgreSQL/Flyway, restricted database roles, forced RLS, tenant membership verification, Keycloak OIDC/PKCE with local TOTP enrollment policy, organization onboarding, scoped RBAC, append-only audit, invitation outbox/worker operations, structured logs, Prometheus metrics and production deployment templates.

The full item-by-item status uses explicit checked/unchecked markers in [Phase 1 platform foundation checklist](PHASE_1_PLATFORM_FOUNDATION_CHECKLIST.md). Do not use this summary instead of the detailed checklist.

Automated PostgreSQL integration tests cover organization onboarding, rejection of unverified email, tenantless/cross-tenant row isolation, facility-scoped authorization, invitation security and membership-owner safeguards. CI also validates Keycloak PKCE/TOTP settings, production Compose syntax, backend/frontend builds and container images.

### Remaining Phase 1 exit gates

- Complete a fresh Keycloak realm import and real browser login, TOTP enrollment, token refresh/logout and organization-onboarding smoke test.
- Provision production Keycloak with HTTPS, exact redirect URIs, enforced MFA, brute-force controls and restricted administrators.
- Inject production database, encryption, HMAC and identity secrets through a managed secret store.
- Provision the production database, ingress/TLS/WAF/trusted-proxy policy, worker supervision, backups and recovery drills.
- Configure production Prometheus alerting, centralized logs, trace export and on-call ownership.
- Obtain independent security, privacy/legal and hosting approval.

The automated tenant-onboarding and negative-isolation exit tests are implemented. The full Phase 1 release remains open until the real Keycloak smoke test and external release gates are signed off. Do not process live patient data.
