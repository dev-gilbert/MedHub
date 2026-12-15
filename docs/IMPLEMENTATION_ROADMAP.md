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

Implemented on `phase-1/platform-foundation` and covered by the current draft PR:

- Platform scaffolding, PostgreSQL/Flyway, CI and local development.
- Tenant membership verification, transaction-local RLS, separate API/migrator/worker roles.
- Database-backed organization/facility authorization and append-only audit.
- Secure invitation acceptance, encrypted transactional delivery outbox, isolated worker, retries and operational dead-letter controls.
- Verified-identity organization onboarding, first facility, organization owner, default department/service point, facility administrator role template and scoped organization administration APIs.

Current Phase 1 exit gaps:
- Configure a real OIDC provider and frontend browser client; frontend remains a shell.
- Implement a real invitation email/SMS sender and provider-specific idempotency; delivery stays disabled.
- Add platform-level abuse/rate limiting for public onboarding and production ingress controls.
- Add organization/facility profile editing and a user-facing administration workspace.
- Complete production deployment/secrets/monitoring, independent security review and operational recovery drills.

Do not treat Phase 1 as production-ready or load real patient data. The next product slice is the outpatient MVP, but complete the Phase 1 exit gaps and obtain facility stakeholder review before clinical workflows.
