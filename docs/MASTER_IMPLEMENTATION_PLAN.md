# MedHub master implementation plan

**Repository:** `dev-gilbert/MedHub`  
**Control branch:** `phase-1/platform-foundation`  
**Plan revision:** 3  
**Status baseline:** 17 December 2026  
**Last verified green implementation commit:** `565405ade872935f4640935b4cb7740f0f480a0c`  
**Latest patient-governance code commit:** `233fddd7bfdff7e6817a24b7845c10dcf9248673`  
**Current CI:** push run #1383 / `49924673140` was queued for the latest patient-governance code commit at last inspection  
**Release posture:** NO-GO for live patient data. Synthetic data only.

> This document is the master control plan. Detailed module specifications, migrations, test plans and runbooks remain authoritative for technical behavior. If this plan and a detailed document disagree, record and resolve the discrepancy here; do not silently assume a feature is complete.

## 1. How to read status

Implementation, automated verification, UAT and approval are separate dimensions. A checked implementation item does not imply clinical approval or production readiness.

### Implementation status
- `NOT_STARTED`: no implementation evidence found.
- `PARTIAL`: some layers or workflows exist, but the complete requirement is not implemented.
- `IMPLEMENTED`: implementation evidence exists for the defined scope. This does not imply tests or approvals passed.

### Verification status
- `NOT_TESTED`: no sufficient evidence found.
- `PARTIAL`: unit/build or limited integration coverage exists, but required behavioral/security/concurrency coverage remains.
- `PASSED`: required automated tests for the defined scope pass on the identified commit.

### UAT and approval status
- `NOT_RUN`, `IN_PROGRESS`, `PASSED`, `FAILED`, or `NOT_APPLICABLE`.
- Clinical, finance, privacy, security, legal, hosting and facility approvals must identify the approving role, evidence, date and tested commit. Never infer approval from code or CI.

Every feature must have an owner, acceptance criteria, dependencies and evidence link before it can be marked complete. When evidence is missing, keep the status conservative.

## 2. Current phase decision

**Current delivery phase: Phase 3 engineering in progress; Phase 2 release/governance gates remain open.**  
**Current workstream: Phase 3 laboratory, pharmacy and inventory engineering, with Phase 2 closure retained as a release dependency.**  
**Phase 3 entry: ENGINEERING AUTHORIZED BY PROJECT OWNER; RELEASE GATE REMAINS BLOCKED.**

Phase 1 platform capabilities are substantially implemented and CI-backed, but production/manual gates remain. Phase 2 has substantial schema, API and UI implementation. Its own checklist explicitly says implementation slices are present while functional UAT and release gates remain open.

CI run #1305 passed both frontend and backend jobs on commit `565405ade872935f4640935b4cb7740f0f480a0c`. Frontend lint, type-check, Vitest, build, container and Compose/Keycloak configuration checks passed; backend PostgreSQL-backed verification and container build passed. This is automated pipeline evidence only. It does not close broader concurrency/security coverage, UAT, clinical governance, independent review or production gates.

### Phase 2 blockers that must be closed before Phase 3
1. Complete remaining verification of visit-level triage association through the existing shared queue-ticket/appointment keys, especially broader tenant/facility authorization-boundary tests. Queue-linked, appointment-only, unlinked and ambiguous matching cases are implemented and covered by PostgreSQL integration tests on the green CI commit.
2. Guardian/proxy lifecycle and consent downstream enforcement remain PARTIAL. Relationship create/list/revoke, verified authority create/list/revoke and consent capture/history UI now exist; end-to-end scope enforcement, re-verification and authorization tests remain.
3. Duplicate review, proposal, independent approval/rejection and third-party execution screens now exist. Interactive browser tests, full PostgreSQL endpoint authorization coverage and UAT remain.
4. Diagnosis terminology governance and facility clinical review.
5. Scheduling, queue, order and billing concurrency/failure-recovery tests.
6. Finance reconciliation signed against a controlled source extract.
7. Full role-based synthetic outpatient UAT.
8. Independent security/privacy and Rwanda legal/regulatory/hosting review.
9. Production identity, secrets, backups/restore, alerting, incident response and facility approval.
10. Documentation drift and release evidence reconciliation.

The project owner has explicitly authorized Phase 3 engineering in parallel with Phase 2 closure. This is an engineering-only sequencing exception, not a waiver of Phase 2 software, UAT, governance or production gates. Do not release Phase 3 or start Phase 4 until the applicable Phase 2 gates are accepted. If a Phase 2 defect affects a Phase 3 dependency, pause that dependent work and close the defect first.

## 3. Phase 0: discovery and governance

| ID | Requirement | Implementation | Verification / evidence | UAT / approval |
|---|---|---|---|---|
| P0-01 | Product scope, personas and Rwanda-first direction documented | IMPLEMENTED | PARTIAL | NOT_RUN |
| P0-02 | OpenClinic reference analysis and product differentiation documented | IMPLEMENTED | PARTIAL | NOT_RUN |
| P0-03 | Facility workflow observation/interviews and workflow sign-off | PARTIAL | NOT_TESTED | NOT_RUN |
| P0-04 | Rwanda legal/regulatory, health-data and retention mapping | PARTIAL | NOT_TESTED | NOT_RUN |
| P0-05 | Clinical safety and privacy risk registers with owners/mitigations | PARTIAL | NOT_TESTED | NOT_RUN |
| P0-06 | Hosting, data residency, connectivity, support and integration assumptions approved | PARTIAL | NOT_TESTED | NOT_RUN |
| P0-07 | Terminology licensing and governance approach approved | PARTIAL | NOT_TESTED | NOT_RUN |

**Exit:** high-risk assumptions have named owners, mitigations and stakeholder approval. Phase 0 documentation alone is not proof that discovery was completed with a real facility.

## 4. Phase 1: platform foundation

| ID | Requirement | Implementation | Verification | UAT / approval |
|---|---|---|---|---|
| P1-01 | Repository conventions, contribution process and architecture decision records | IMPLEMENTED | PARTIAL | NOT_APPLICABLE |
| P1-02 | Java 21/Spring Boot API and React/TypeScript/Vite application | IMPLEMENTED | PASSED on CI #1276 | NOT_APPLICABLE |
| P1-03 | PostgreSQL/Flyway migrations and tenant-aware relational constraints | IMPLEMENTED | PASSED for current CI suite | NOT_APPLICABLE |
| P1-04 | Separate migration/API/worker roles and forced RLS | IMPLEMENTED | PARTIAL; broader adversarial/concurrency review remains | NOT_RUN |
| P1-05 | OIDC issuer/subject identity, tenant membership and request context | IMPLEMENTED | PARTIAL; browser/production smoke remains | NOT_RUN |
| P1-06 | Keycloak PKCE browser login and local TOTP enrollment policy | IMPLEMENTED | Config CI PASSED; real browser flow NOT_TESTED | NOT_RUN |
| P1-07 | Organization registration and initial facility/owner provisioning | IMPLEMENTED | PostgreSQL integration coverage PASSED in CI | NOT_RUN |
| P1-08 | Branch, department, service-point and administrator workspace | IMPLEMENTED | PARTIAL; fresh-realm browser smoke remains | NOT_RUN |
| P1-09 | Scoped RBAC, invitations and membership lifecycle | IMPLEMENTED | PARTIAL; broader negative and browser coverage remains | NOT_RUN |
| P1-10 | Append-only audit pipeline | IMPLEMENTED | PARTIAL; retention/archive/review policy remains | NOT_RUN |
| P1-11 | Worker/outbox retry, dead-letter and heartbeat operations | IMPLEMENTED | PARTIAL; crash/recovery and operational ownership remain | NOT_RUN |
| P1-12 | Structured logs, health endpoints and Prometheus scrape baseline | IMPLEMENTED | CI PASSED for configuration/build; operations NOT_TESTED | NOT_RUN |
| P1-13 | Production Keycloak, enforced MFA, secret manager and rotation | PARTIAL | NOT_TESTED | NOT_RUN |
| P1-14 | Production database, TLS/WAF/proxy, backups and restore | PARTIAL | NOT_TESTED | NOT_RUN |
| P1-15 | Central logs, traces, alerting, SLOs and on-call ownership | PARTIAL | NOT_TESTED | NOT_RUN |
| P1-16 | Accessibility and supported-browser/device review | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P1-17 | Branch protection and required checks verified in repository settings | PARTIAL | NOT_TESTED | NOT_RUN |

**Phase 1 conclusion:** platform foundation is sufficient to continue synthetic Phase 2 engineering. Phase 1 production exit remains open.

## 5. Phase 2: outpatient MVP

### 5.1 Patient administration and master patient index

| ID | Requirement | Implementation | Verification | UAT |
|---|---|---|---|---|
| P2-PAT-01 | Facility-scoped patient search and registration | IMPLEMENTED | PARTIAL; unit and PostgreSQL tests exist | NOT_RUN |
| P2-PAT-02 | Server-generated MRN and normalized identifiers | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-PAT-03 | Duplicate candidate detection and human review creation | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-PAT-04 | Duplicate review decision, independent approval and merge API | IMPLEMENTED | PARTIAL; PostgreSQL merge/rollback/concurrency tests exist | NOT_RUN |
| P2-PAT-05 | Duplicate review worklist, decision, merge proposal, independent approval/rejection and third-party execution frontend workflow | IMPLEMENTED | PARTIAL; static rendering and service permission tests added, interactive workflow and PostgreSQL endpoint tests pending CI | NOT_RUN |
| P2-PAT-06 | Merge provenance, source identity retention and facility access revocation | IMPLEMENTED | PARTIAL; PostgreSQL history tests exist | NOT_RUN |
| P2-PAT-07 | Guardian/proxy relationship, verified authority, scope, expiry, revocation and re-verification | PARTIAL; relationship and authority create/list/revoke APIs and UI implemented; periodic re-verification and downstream proxy action enforcement remain | PARTIAL; authorization-denial unit tests added; lifecycle integration and UAT remain | NOT_RUN |
| P2-PAT-08 | Consent event capture, refusal, withdrawal, expiry, history and downstream enforcement | PARTIAL; append-only capture/history UI and proxy-authority checks implemented; purpose-specific downstream gates and effective-state enforcement remain | PARTIAL; append-only integration tests exist; refusal/withdrawal/proxy authorization tests remain | NOT_RUN |
| P2-PAT-09 | Patient identifier lifecycle and correction governance | PARTIAL | NOT_TESTED | NOT_RUN |
| P2-PAT-10 | Cross-tenant/facility and access-negative tests across MPI workflows | PARTIAL | PARTIAL; permission-denial tests added for duplicate/merge worklists and representative governance; broader PostgreSQL RLS/facility tests remain | NOT_RUN |

Acceptance includes human review, proposer/approver separation, deterministic locking, idempotency, preservation of signed notes/invoices/ledger facts, source identity provenance, no implicit transfer of proxy authority/consent and access revocation. See the final-hardening plan.

### 5.2 Scheduling, appointments and queue

| ID | Requirement | Implementation | Verification | UAT |
|---|---|---|---|---|
| P2-SCH-01 | Provider/resource schedules and availability | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-SCH-02 | Exclusive and capacity-based booking | IMPLEMENTED | PARTIAL; race tests outstanding | NOT_RUN |
| P2-SCH-03 | Appointment booking, reschedule, cancel and no-show | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-SCH-04 | Walk-in registration and check-in | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-SCH-05 | Queue creation, worklists and state transitions | IMPLEMENTED | PARTIAL; transition/retry tests outstanding | NOT_RUN |
| P2-SCH-06 | Facility-number allocation concurrency and idempotency | PARTIAL | NOT_TESTED | NOT_RUN |
| P2-SCH-07 | Cross-facility authorization and queue recovery tests | PARTIAL | NOT_TESTED | NOT_RUN |

Acceptance: deterministic PostgreSQL concurrency tests prove exclusive slots allow one booking, capacity-N allows exactly N, number allocation is unique, and retries do not create duplicate appointments or queue tickets.

### 5.3 Triage and clinical encounters

| ID | Requirement | Implementation | Verification | UAT |
|---|---|---|---|---|
| P2-CLI-01 | Triage observation schema, units and range validation | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-CLI-02 | Facility triage protocol draft, two-person approval and immutable versions | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-CLI-03 | Clinician-assigned acuity, escalation and handoff acknowledgement | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-CLI-04 | Encounter lifecycle and queue/appointment synchronization | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-CLI-05 | Draft, signed and amended note chain with immutable signed content | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-CLI-06 | Diagnosis capture and history | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-CLI-07 | Facility-approved diagnosis terminology catalogue/versioning | PARTIAL | NOT_TESTED | NOT_RUN |
| P2-CLI-08 | Follow-up tasks, assignment, overdue processing and worklist | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-CLI-09 | Explicit triage-to-encounter/queue visit association through shared queue-ticket/appointment keys | IMPLEMENTED; history projection returns encounter ID/number only for one unambiguous visit match | PARTIAL; PostgreSQL tests for queue-linked, appointment-only, unlinked and ambiguous observations passed in CI #1305; broader tenant/facility authorization-boundary coverage remains | NOT_RUN |
| P2-CLI-10 | Encounter drill-down: notes, diagnoses, orders, invoices, identity provenance and audit permission | IMPLEMENTED for supported linked records | PARTIAL; interaction and authorization tests remain | NOT_RUN |
| P2-CLI-11 | Full clinical safety suite and clinician governance review | NOT_STARTED | NOT_TESTED | NOT_RUN |

**Critical data-integrity rule:** never associate triage observations to an encounter using patient ID alone. The existing schema carries explicit queue-ticket and appointment references on both triage observations and encounters. The history projection resolves through those visit keys within the same tenant, facility and patient, and exposes a link only when exactly one encounter matches. Zero matches remain UNLINKED; multiple matches remain AMBIGUOUS. Appointment-only, queue-linked, unlinked and ambiguous-match PostgreSQL tests pass on the current green commit. Complete broader tenant/facility authorization-boundary tests before marking verification PASSED.

MedHub records clinician-assigned acuity; it must not autonomously calculate acuity, diagnose or recommend treatment.

### 5.4 Service catalogue and clinical orders

| ID | Requirement | Implementation | Verification | UAT |
|---|---|---|---|---|
| P2-ORD-01 | Facility service catalogue and service lifecycle | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-ORD-02 | Immutable tariff versions and historical price linkage | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-ORD-03 | Facility default and service-specific prepaid/postpaid policies | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-ORD-04 | Encounter-linked clinical order creation and transitions | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-ORD-05 | Prepaid gate and separation of clinical state from payment state | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-ORD-06 | Authorized price override with reason and actor | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-ORD-07 | Full positive/negative transition, tariff-history and policy integration tests | PARTIAL | NOT_TESTED | NOT_RUN |

### 5.5 Billing, payments, refunds and receipts

| ID | Requirement | Implementation | Verification | UAT |
|---|---|---|---|---|
| P2-FIN-01 | Invoice issue and immutable line snapshots | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-FIN-02 | Prepaid/postpaid enforcement | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-FIN-03 | Manual payment capture, partial/full payment and idempotency | IMPLEMENTED | PARTIAL; concurrency tests outstanding | NOT_RUN |
| P2-FIN-04 | Refund/reversal and immutable receipt history | IMPLEMENTED | PARTIAL; concurrency tests outstanding | NOT_RUN |
| P2-FIN-05 | Invoice void with reason and actor | IMPLEMENTED | PARTIAL; payment race tests outstanding | NOT_RUN |
| P2-FIN-06 | Ledger-derived balance and discrepancy reporting | IMPLEMENTED | PARTIAL; independent finance reconciliation outstanding | NOT_RUN |
| P2-FIN-07 | Exact arithmetic, currency separation and date-basis validation | IMPLEMENTED in documented design; independent validation outstanding | PARTIAL | NOT_RUN |
| P2-FIN-08 | Payment gateway integration | NOT_STARTED; intentionally deferred pending partner contract/sandbox | NOT_TESTED | NOT_APPLICABLE until approved |
| P2-FIN-09 | Concurrent payment, overpayment, refund and void/payment race tests | PARTIAL | NOT_TESTED | NOT_RUN |

Use exact NUMERIC/integer minor units. For each invoice and currency reconcile immutable issued charges against posted collections less posted refunds/reversals. No unexplained difference is acceptable.

### 5.6 Reports, exports and follow-up

| ID | Requirement | Implementation | Verification | UAT |
|---|---|---|---|---|
| P2-REP-01 | Follow-up worklists and overdue processing | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-REP-02 | Operational reports and metric dictionary | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-REP-03 | Tenant/facility scoping and minimized read audit | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-REP-04 | Patient-directory CSV export with purpose, allowlist and authorization | IMPLEMENTED | PostgreSQL tests exist; latest suite must remain green | NOT_RUN |
| P2-REP-05 | Checksum, expiry and authenticated download audit | IMPLEMENTED | PostgreSQL tests exist | NOT_RUN |
| P2-REP-06 | PDF/XLSX export and asynchronous large export | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P2-REP-07 | Encrypted object storage and lifecycle policy | PARTIAL; private filesystem volume exists | NOT_TESTED | NOT_RUN |
| P2-REP-08 | Export access revocation, expiry and broader abuse tests | PARTIAL | NOT_TESTED | NOT_RUN |

### 5.7 Phase 2 verification and release

| ID | Requirement | Implementation | Verification | UAT / approval |
|---|---|---|---|---|
| P2-QA-01 | Unit and service tests for core workflows | IMPLEMENTED | PARTIAL | NOT_RUN |
| P2-QA-02 | PostgreSQL tenant/facility negative tests across all Phase 2 resources | PARTIAL | NOT_TESTED | NOT_RUN |
| P2-QA-03 | Deterministic concurrency and failure-recovery suite | PARTIAL | NOT_TESTED | NOT_RUN |
| P2-QA-04 | End-to-end role-based synthetic UAT protocol | IMPLEMENTED as a runbook | NOT_RUN | NOT_RUN |
| P2-QA-05 | Reception UAT | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P2-QA-06 | Nursing/triage UAT | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P2-QA-07 | Clinician UAT | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P2-QA-08 | Cashier and finance UAT/reconciliation | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P2-QA-09 | Facility administrator UAT | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P2-QA-10 | Clinical governance approval | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P2-QA-11 | Independent security/privacy assessment | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P2-QA-12 | Rwanda legal/regulatory/hosting/retention approval | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P2-QA-13 | Production identity, secrets, monitoring and incident response | PARTIAL | NOT_TESTED | NOT_RUN |
| P2-QA-14 | Backup restore and RPO/RTO drill | NOT_STARTED | NOT_TESTED | NOT_RUN |
| P2-QA-15 | Facility leadership go-live decision | NOT_STARTED | NOT_TESTED | NOT_RUN |

## 6. Phase 3: diagnostics and medication

**Entry status: ENGINEERING IN PROGRESS by explicit project-owner direction. Phase 2 release/governance gates remain open; no production release or Phase 4 transition is authorized.**
**Latest automated Phase 3 evidence:** code commit `5c298e2b4108e8069961a43a2ee0b4ee40326658` passed both backend and frontend jobs in [CI run #1704](https://github.com/dev-gilbert/MedHub/actions/runs/52022109662). This covers PostgreSQL-backed synthetic integration tests, frontend lint/type-check/Vitest, Chromium Playwright workflow, backend/frontend container builds, Compose validation and Keycloak/production configuration checks. This is not human UAT or external approval.

### Laboratory
- [ ] P3-LAB-01 Laboratory department/service-point configuration.
- [ ] P3-LAB-02 Versioned test catalogue, panels, specimen types, units and reference-range governance.
- [x] P3-LAB-03 Encounter/order-linked laboratory worklists.
- [ ] P3-LAB-04 Specimen collection, patient/order matching, barcode and accessioning.
- [x] P3-LAB-05 Specimen receipt, rejection, recollection and reason history.
- [x] P3-LAB-06 Chain of custody and specimen lifecycle.
- [ ] P3-LAB-07 Result entry, validation, verification and signed result provenance. (partial scope exists; full acceptance remains open)
- [x] P3-LAB-08 Result amendment/correction without silent overwrite.
- [ ] P3-LAB-09 Critical result escalation, recipient acknowledgement and clinician review.
- [x] P3-LAB-10 Turnaround-time metrics and worklist aging.
- [ ] P3-LAB-11 Analyzer integration adapters, mapping, message validation and monitoring.
- [ ] P3-LAB-12 Integration retry, idempotency, dead-letter and reconciliation tests.

### Medication and pharmacy
- [ ] P3-PHA-01 Medication product catalogue and facility formulary.
- [ ] P3-PHA-02 Prescription creation, validation, authorization and signing.
- [ ] P3-PHA-03 Pharmacist review and clarification workflow.
- [x] P3-PHA-04 Dispensing worklists and full/partial dispensing.
- [ ] P3-PHA-05 Substitution with authorization, reason and traceability.
- [ ] P3-PHA-06 Dispensing cancellation, return and reversal. (cancellation and attested return implemented; full reversal remains open)
- [ ] P3-PHA-07 Patient medication history.
- [ ] P3-PHA-08 Medication administration foundations and safety checks.
- [x] P3-PHA-09 Prescription/dispensing audit and access control.

### Inventory and suppliers
- [ ] P3-INV-01 Inventory item catalogue and unit-of-measure governance.
- [x] P3-INV-02 Supplier records and procurement references.
- [x] P3-INV-03 Purchase request/order and receiving workflow.
- [x] P3-INV-04 Stock lots, batches and expiry dates.
- [x] P3-INV-05 Immutable stock movement ledger.
- [x] P3-INV-06 Transfers, adjustments, returns and stocktake with reason/actor.
- [x] P3-INV-07 Low-stock, near-expiry and expired-stock alerts. (facility-configurable thresholds)
- [ ] P3-INV-08 Inventory valuation and reconciliation. (partial scope exists; full acceptance remains open)
- [ ] P3-INV-09 Supplier integration adapters and contract tests.
- [Phase 3 synthetic UAT and approval register](PHASE_3_SYNTHETIC_UAT_AND_APPROVAL_REGISTER.md)

### Phase 3 exit
- [ ] Qualified laboratory and pharmacy stakeholders approve workflows and terminology.
- [x] Specimen/result traceability tests pass end to end. (automated synthetic integration tests; human UAT still pending)
- [x] Prescription/dispensing safety tests pass. (automated workflow and concurrency tests; clinical approval still pending)
- [ ] Stock movement and financial/inventory reconciliation pass.
- [ ] Analyzer/supplier contract tests pass.
- [ ] Synthetic role-based UAT passes.
- [ ] Clinical governance approval and release decision recorded.

## 7. Phase 4: inpatient and advanced operations

- [ ] P4-01 Admission, discharge and transfer (ADT).
- [ ] P4-02 Ward, room and bed inventory with occupancy/transfer constraints.
- [ ] P4-03 Nursing assessments, care plans, observations and shift handover.
- [ ] P4-04 Medication administration and medication reconciliation.
- [ ] P4-05 Imaging orders, scheduling, reporting and PACS/DICOM integration.
- [ ] P4-06 Insurance eligibility, claims, remittance and reconciliation.
- [ ] P4-07 Procurement and purchasing lifecycle.
- [ ] P4-08 HR/staffing integrations and role lifecycle.
- [ ] P4-09 Advanced operational and clinical reporting.
- [ ] P4-10 Ward simulation, downtime validation, UAT and governance approval.

## 8. Phase 5: ecosystem and scale

- [ ] P5-01 Patient portal and identity-safe proxy access.
- [ ] P5-02 Governed FHIR profiles and HL7 v2 interoperability.
- [ ] P5-03 Rwanda national/RMS integrations where authorized and contracted.
- [ ] P5-04 Mobile-first workflows and supported device validation.
- [ ] P5-05 Carefully scoped offline workflows with conflict resolution and audit.
- [ ] P5-06 Telehealth workflows and secure communications.
- [ ] P5-07 Advanced analytics with privacy and access governance.
- [ ] P5-08 Dedicated-tenant deployment and migration options.
- [ ] P5-09 Scale, resilience, load/soak and disaster-recovery validation.

## 9. Cross-phase non-functional requirements

These apply to every feature, not only the platform phase.

- [ ] NF-01 Tenant isolation enforced in API, database, search, reports, exports, files, caches, jobs and callbacks.
- [ ] NF-02 Facility scope enforced for every facility-owned operation.
- [ ] NF-03 Least-privilege permission checks and negative authorization tests.
- [ ] NF-04 Audit actor, action, resource, outcome, time, reason and correlation provenance.
- [ ] NF-05 Immutable clinical and financial facts with explicit correction/reversal workflows.
- [ ] NF-06 Idempotency and concurrency control for externally retried or financially material operations.
- [ ] NF-07 Safe error handling, PHI-minimized logs and no sensitive metric labels.
- [ ] NF-08 Accessibility, localization, responsive behavior and supported-browser checks.
- [ ] NF-09 Migration fresh-install and upgrade tests; reviewed rollback/forward-fix plan.
- [ ] NF-10 Dependency, container, secret, SAST/DAST and penetration assessments.
- [ ] NF-11 Encrypted backups, restore drills, approved RPO/RTO and incident response.
- [ ] NF-12 Retention, legal hold, deletion/expiry and audit archive policies.
- [ ] NF-13 Operational dashboards, alert routing, on-call ownership and runbooks.
- [ ] NF-14 Data processing agreements, subprocessor inventory and data residency assessment.
- [ ] NF-15 Staff training, support access governance and downtime procedures.

## 10. Immediate execution backlog

Work in this order on the existing branch. Do not merge to `main` during these implementation slices.

| Order | Work item | Required outcome | Blocks |
|---|---|---|---|
| 1 | Reconcile documentation and repository status | README, phase checklists and tenancy docs agree with the master plan; actual migration head and lockfile state verified | All subsequent work |
| 2 | Triage-to-encounter verification | Queue/appointment relationship projection, ambiguous-match safety and PostgreSQL tests | Clinical record integrity |
| 3 | Patient governance UI and services | Duplicate-review screens, guardian/proxy lifecycle and consent workflows | MPI closure |
| 4 | Consent enforcement and identity governance | Enforced scope/withdrawal and re-verification across applicable workflows | MPI closure |
| 5 | Clinical terminology and encounter test coverage | Approved terminology integration points, transition and drill-down tests | Clinical UAT |
| 6 | Scheduling/queue concurrency | PostgreSQL race, idempotency, retry and rollback suite | Outpatient reliability |
| 7 | Orders/billing concurrency | Payment/refund/void race tests and exact reconciliation | Finance UAT |
| 8 | Export/report hardening | Broader format/storage/expiry and authorization coverage | Reporting closure |
| 9 | Synthetic role UAT | All roles execute the complete outpatient journey and sign evidence | Phase 2 exit |
| 10 | External and production gates | Clinical, finance, security, privacy, legal, hosting, backup and facility approvals | Phase 2 release |

### Engineering execution rules
1. Inspect the actual schema, migration history, API, UI and tests before changing a feature.
2. Do not infer a relationship from patient ID alone where visit-level linkage is required.
3. Add a migration for schema changes; never rewrite an already-applied migration.
4. Add PostgreSQL integration tests for tenant/facility constraints and transactional invariants.
5. Add frontend tests for user-visible flows and permission states.
6. Run formatting, lint, type checks, unit tests, integration tests and production builds.
7. Update this plan and the detailed checklist in the same implementation slice.
8. Commit to `phase-1/platform-foundation`; inspect CI on the exact commit.
9. Report incomplete items honestly. Never claim UAT or external approval without evidence.
10. Keep synthetic data only until all required release approvals are recorded.

## 11. Definition of done and phase transition policy

A feature is complete only when:
- behavior, edge cases and acceptance criteria are documented;
- tenant, facility and permission boundaries are enforced;
- validation, audit and provenance are implemented;
- migration and rollback/forward-fix implications are reviewed;
- automated tests pass, including PostgreSQL where database behavior matters;
- frontend behavior is tested where a UI exists;
- accessibility and safe observability are considered;
- runbooks and related documentation are updated;
- clinical owner approval is obtained where care is affected.

A phase is complete only when all required feature rows are implemented, required automated verification is passed, UAT is passed, all external approvals are recorded, and the phase exit decision identifies the exact tested commit SHA.

**Phase transition rule:** Phase 3 engineering may continue under the explicit owner-directed exception, but Phase 2 release/governance gates remain mandatory. Phase 4 cannot start until every Phase 3 requirement, automated test, human UAT and external approval is complete and recorded against one exact tested commit. If a Phase 2 gap affects a Phase 3 dependency, pause that dependent work and close the Phase 2 gap first.

## 12. Source documents

- [Product requirements](PRODUCT_REQUIREMENTS.md)
- [OpenClinic analysis](OPENCLINIC_ANALYSIS.md)
- [System architecture](SYSTEM_ARCHITECTURE.md)
- [Database ERD](DATABASE_ERD.md)
- [Module specifications](MODULE_SPECIFICATIONS.md)
- [Security and compliance](SECURITY_AND_COMPLIANCE.md)
- [API and integrations](API_AND_INTEGRATIONS.md)
- [UI/UX specification](UI_UX_SPECIFICATION.md)
- [Implementation roadmap](IMPLEMENTATION_ROADMAP.md)
- [Testing and deployment](TESTING_AND_DEPLOYMENT.md)
- [Phase 1 platform checklist](PHASE_1_PLATFORM_FOUNDATION_CHECKLIST.md)
- [Phase 2 outpatient specification](PHASE_2_OUTPATIENT_MVP.md)
- [Phase 2 outpatient checklist](PHASE_2_OUTPATIENT_MVP_CHECKLIST.md)
- [Phase 2 UAT protocol](PHASE_2_OUTPATIENT_UAT.md)
- [Phase 2 final hardening](PHASE_2_FINAL_HARDENING.md)
- [Synthetic UAT runbook](PHASE_2_SYNTHETIC_UAT_RUNBOOK.md)
- [Production identity, backup and deployment](PRODUCTION_IDENTITY_BACKUP_AND_DEPLOYMENT.md)
- [Phase 1.10 identity/admin portal](PHASE_1_10_IDENTITY_AND_ADMIN_PORTAL.md)
- [Organization onboarding and administration](ORGANIZATION_ONBOARDING_AND_ADMINISTRATION.md)
- [Tenant identity and RLS](TENANCY_AND_IDENTITY.md)
- [Observability baseline](../infra/observability/README.md)

---
**Current decision: continue Phase 3 engineering on `phase-1/platform-foundation` under the owner-directed exception. Phase 2 release/governance gates remain open. Phase 3 exit is not accepted, production is not approved, and Phase 4 remains blocked.**
