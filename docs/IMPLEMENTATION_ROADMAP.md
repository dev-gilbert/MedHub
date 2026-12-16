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

## Current engineering status (17 December 2026)

**Current delivery phase: Phase 2, outpatient MVP closure.** Work continues on `phase-1/platform-foundation`. The platform foundation is substantially implemented and CI-backed; production identity, secrets, infrastructure, monitoring, restore and independent approval gates remain open.

Phase 2 implementation includes patient/MPI services, duplicate merge APIs, appointments and queues, triage protocols/observations, encounters and note signing/amendments, diagnoses, service catalog/orders, prepaid/postpaid billing, manual payments/refunds/receipts, follow-up, reports, audited CSV export, merged-identity history and patient-chart encounter drill-down. The migration history reaches V45. This is not a completed outpatient release.

The master feature-level status, verification state, UAT state, dependencies and ordered backlog are maintained in [MASTER_IMPLEMENTATION_PLAN.md](MASTER_IMPLEMENTATION_PLAN.md). Use that document as the project control plan and the detailed phase checklists/runbooks for execution evidence.

### Phase 1 remaining exit gates

- Fresh Keycloak realm import and real browser login, TOTP enrollment, token refresh/logout and onboarding smoke test.
- Production Keycloak with HTTPS, exact redirect URIs, enforced MFA, brute-force controls and restricted administrators.
- Managed production secrets, access review and rotation drill.
- Production database, ingress/TLS/WAF/trusted-proxy policy, worker supervision, backups and recovery drills.
- Production alert rules, centralized log retention/forwarding, trace export and on-call ownership.
- Accessibility and supported-browser/device review.
- Branch protection and required checks verified in repository settings.
- Independent security, privacy/legal and hosting approval.

### Phase 2 exit rule

Phase 2 remains open until the mandatory software features, PostgreSQL security/concurrency tests, complete synthetic role-based UAT, exact finance reconciliation, clinical governance, independent security/privacy review and legal/hosting/operational approvals are complete. Do not process live patient data.

### Phase 3 entry rule

Phase 3 diagnostics and medication work is blocked until Phase 2 exit is formally recorded against an exact tested commit. If a Phase 2 gap is discovered during later work, pause dependent work and close the gap first.
