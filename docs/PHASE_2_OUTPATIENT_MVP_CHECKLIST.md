# Phase 2 outpatient MVP implementation checklist

**Working branch:** phase-1/platform-foundation  
**Status:** Patient governance UI/API slices are implemented on the working branch; CI verification, full authorization/lifecycle tests, functional UAT and release gates remain open. Do not process live patient data.  
**Rule:** checked means implementation is present and current repository CI validates the build/migrations plus its available automated tests. Unchecked behavioral, concurrency and UAT items remain required; a green build is not clinical or production sign-off.

## 2.1 Domain schema and invariants
- [x] ✓ V21 patient master, identifiers, relationships, consent, duplicate review and merge provenance tables.
- [x] ✓ V21 facility service catalog and prepaid/postpaid policy tables.
- [x] ✓ V21 provider schedule, appointment, walk-in-compatible, queue and triage observation tables.
- [x] ✓ V21 encounter, versioned notes, diagnoses and clinical order tables.
- [x] ✓ V21 invoice, line, manual payment and follow-up tables.
- [x] ✓ Forced tenant RLS policies on all Phase 2 tenant-owned tables.
- [x] ✓ Facility-aware foreign keys and explicit composite unique keys.
- [x] ✓ Database constraints for core lifecycle values, observation ranges, amounts and identifier uniqueness.
- [x] ✓ Database trigger prevents update/delete of signed or amended clinical notes.
- [x] ✓ V22 adds tenant-wide patient identity with explicit facility access grants and revocation state; PostgreSQL CI passed in run #644.
- [x] ✓ V23 adds a dedicated patient facility-access permission; PostgreSQL CI passed in run #644.
- [x] ✓ V24 trigger seeds patient-administration permissions for organization-owner/facility-admin templates, including roles created during onboarding; PostgreSQL CI passed in run #662.
- [x] ✓ V32 approved facility triage protocol schema, RLS, two-person approval and immutable approved definitions; PostgreSQL integration test added.
- [x] ✓ V33 immutable service/tariff version history linked to orders and invoice lines; PostgreSQL integration test added.
- [x] ✓ V34 guarded reasoned invoice voiding; V35 stores tariff override reason and actor.
- [x] ✓ V36 adds reasoned encounter cancellation and protects linked queue/appointment consistency.
- [x] ✓ V37 adds action-specific encounter and order transition permissions.
- [x] ✓ V38 seeds receptionist, triage nurse, clinician and cashier system role templates; system-template appointment requires explicit scoped assignment authority.
- [ ] ✗ Independent schema and authorization design review for MPI, triage governance, tariff versioning and financial ledger migrations.
- [ ] ✗ Add trigger-level validation for every state transition and signed-note amendment chain.
- [ ] ✗ Add PostgreSQL negative tests for every new table, tenant and facility boundary.
- [ ] ✗ Add concurrency tests for number allocation, booking and payment posting.

## 2.2 Patient administration / MPI
- [x] ✓ Facility-scoped patient search API with name, MRN, phone and identifier search; searches are audited without persisting search terms.
- [x] ✓ Patient registration API with server-generated facility MRN and normalized optional identifier.
- [x] ✓ Registration rejects likely exact demographic/phone duplicates and returns candidate records for human review.
- [x] ✓ Explicit duplicate-review opening API with reason and audit event.
- [x] ✓ Duplicate review decision, independent approval and transactional merge API.
- [x] ✓ Explicit patient facility-access grant/revoke API with reason, facility authorization and active-work revocation guard.
- [x] ✓ Representative relationship create/list/revoke APIs with active patient access checks; revoking a relationship also revokes its dependent representative authorities.
- [x] ✓ Verified representative authority create/list/revoke APIs with scoped authority, verifier identity, validity dates and revocation reason.
- [x] ✓ Append-only consent capture/history API supports GRANTED, REFUSED, WITHDRAWN and EXPIRED events; proxy consent requires a separate active authority with CONSENT_DECISION scope.
- [ ] ✗ Complete purpose-specific downstream consent enforcement, current effective-state evaluation, representative re-verification workflow and patient identifier lifecycle APIs.
- [x] ✓ Patient frontend search and registration workspace integrated into facility portal.
- [x] ✓ Duplicate review and merge worklists with decision, merge proposal, independent approval/rejection and separately authorized execution screens.
- [x] ✓ Patient-level guardian/representative relationship, authority and consent history/capture UI, including relationship/authority revocation.
- [ ] ✗ Add browser interaction tests for decision/proposal/approval/execution, consent refusal/withdrawal and representative expiry/revocation; add PostgreSQL endpoint authorization and cross-facility tests.
- [x] ✓ Patient service unit tests cover missing tenant context, missing permission and invalid search terms.
- [x] ✓ New authorization-denial tests cover duplicate review/merge worklists and representative relationship/authority reads and creation.
- [ ] ✗ Add integration tests for guardian/proxy scope, verifier/proposer/approver/executor separation, consent proxy validation, expiry and downstream enforcement.
- [x] ✓ PostgreSQL integration tests for duplicate merge, rollback/concurrency and merged-identity clinical/financial history projection.

## 2.3 Scheduling and queue
- [x] ✓ Database schema for schedules, appointments, walk-ins, check-in, queue lifecycle and concurrency indexes.
- [x] ✓ Schedule/resource availability API with EXCLUSIVE/CAPACITY resource policies and bounded capacity.
- [x] ✓ Appointment booking, reasoned reschedule/cancel/no-show, check-in and state transitions.
- [x] ✓ Walk-in registration, atomic queue ticket creation and queue transition APIs.
- [x] ✓ Scheduling, appointment, walk-in and queue worklists integrated in outpatient workspace.
- [ ] ✗ Slot-race/concurrent booking, queue-state transition, retry/idempotency and cross-facility behavioral tests.

## 2.4 Triage and encounter
- [x] ✓ Triage observation schema with units/range checks and clinician handoff fields.
- [x] ✓ Encounter, note version, diagnosis and follow-up schema.
- [x] ✓ Signed note immutability trigger.
- [x] ✓ Facility triage protocol draft, independent approval, retirement and immutable approved definitions.
- [x] ✓ Observation capture, protocol-bound clinician-assigned acuity, reasoned escalation, assigned-recipient acknowledgement API/UI.
- [x] ✓ Encounter lifecycle, draft/sign/amend note chain, diagnoses and queue/appointment completion synchronization API/UI.
- [x] ✓ Encounter cancellation requires a reason and atomically cancels linked active queue/appointment work.
- [x] ✓ Follow-up task creation, assignment validation, status lifecycle, overdue processing and worklist UI.
- [x] ✓ History projection links triage to an encounter only through explicit shared queue-ticket/appointment keys and only for one unambiguous match; queue-linked, appointment-only, unlinked and ambiguous PostgreSQL cases pass CI #1305.
- [ ] ✗ Broader tenant/facility authorization-boundary tests for triage linkage, facility-approved diagnosis terminology catalogue, full clinical safety test suite and clinician review.

## 2.5 Service catalog and orders
- [x] ✓ Service catalog and facility/service billing-policy schema.
- [x] ✓ Clinical order state and encounter linkage schema.
- [x] ✓ Catalog create/update/activate, immutable tariff versioning, facility default/service policy configuration API/UI.
- [x] ✓ Order create and state transition APIs/UI, linked to immutable service tariff version.
- [x] ✓ Prepaid gate checks the tariff version attached to the order; payment status remains separate from clinical order state.
- [ ] ✗ Full positive/negative order/catalog state-transition, tariff-history and prepaid/postpaid integration tests.

## 2.6 Billing, manual payment and receipts
- [x] ✓ Invoice, immutable line snapshot, manual payment and idempotency schema.
- [x] ✓ Invoice create/issue/void, line snapshots, balance calculation and void reason/actor/time API.
- [x] ✓ Facility default seeds new service policies; service policy governs invoice/order; authorized postpaid downgrade is explicitly gated.
- [x] ✓ Manual payment capture, idempotency, reversal/refund, immutable receipt and refund receipt API/UI.
- [x] ✓ Invoice-to-ledger reconciliation, discrepancy reporting and separate invoice-cohort/cash-period metrics.
- [ ] ✗ Concurrent duplicate capture/refund, overpayment, void-vs-payment race, reversal and ledger reconciliation integration tests.
- [x] ✓ Gateway intentionally disabled. No gateway implementation/activation until partner contract, sandbox, signed callback spec and security approval.

## 2.7 Reports, UAT and release gates
- [x] ✓ Metric dictionary defines event time, numerator/denominator, cohort, current-state caveats, currency and report range.
- [x] ✓ Tenant/facility-scoped operational dashboard and reports; clinical, billing and report reads emit minimized access audit events.
- [x] ✓ Audited patient-directory CSV export/download workflow, private storage, expiry, checksum verification and PostgreSQL integration tests. PDF/XLSX remain deferred.
- [ ] ✗ Add dedicated encounter-detail API contract and PostgreSQL authorization tests; add interaction-level frontend tests for encounter selection, linked resources and financial permission denial.
- [ ] ✗ Execute the complete synthetic outpatient UAT journey with a real facility workflow team.
- [ ] ✗ Reception, nursing, clinician, cashier/finance and facility leadership UAT sign-off.
- [ ] ✗ Independent security/privacy review and comprehensive cross-tenant/facility test report.
- [ ] ✗ Backup/restore and operational recovery drill.
- [ ] ✗ Real facility clinical governance approval for triage protocol content, acuity use, escalation and diagnosis terminology.
- [ ] ✗ Hosting, legal, regulatory, retention and data-processing approval.
- [ ] ✗ Production identity/MFA, secrets, monitoring, alerting, incident response and support access gates.

## Deferred beyond outpatient MVP
- Inpatient/ADT/nursing, laboratory analyzer interfaces, imaging/PACS/DICOM, medication/pharmacy, inventory/procurement, claims/insurer integrations, documents/object storage, FHIR/HL7 partner connectors and patient portal.
- These domains have contracts in PHASE_2_OUTPATIENT_MVP.md but are not represented as implemented features.

**Exit rule:** Phase 2 is not complete until end-to-end UAT, financial reconciliation, tenant/facility security tests, clinical governance and all operational/legal gates are signed. Synthetic data only until then.


## Final hardening references

The detailed closure procedures are maintained in:
- [Final hardening and release gates](PHASE_2_FINAL_HARDENING.md)
- [Synthetic role-based UAT runbook](PHASE_2_SYNTHETIC_UAT_RUNBOOK.md)
- [Production identity, backup and deployment runbook](PRODUCTION_IDENTITY_BACKUP_AND_DEPLOYMENT.md)

These documents define the required execution and approval evidence. Implementation status is recorded in the sections below; documented workflows are not production-approved until the required clinical, finance, privacy, security and facility sign-offs are recorded.


## Implementation continuation: V39 governance data foundation

**Committed migration:** `V39__identity_consent_and_audited_exports.sql`

This migration adds:
- Independent patient-merge request records with proposer/approver separation and execution state.
- Verified, time-bound representative authority with an explicit scope allowlist.
- Append-only consent decision events and database mutation protection.
- Report export request metadata and append-only download audit events.
- Tenant RLS policies and distinct permission keys for review, merge, representative authority, consent and exports.

**Implementation status:** V39 is the persistence/security foundation. The following workflow code and integration coverage have since been added:
- [x] Duplicate review decisions, merge proposal, independent approval/rejection and atomic patient merge service/API.
- [x] PostgreSQL service integration for proposer/approver separation, source provenance and successful merge.
- [x] PostgreSQL rollback and concurrent-write serialization tests for patient identity merges.
- [x] Patient-directory CSV generation, private filesystem storage, authenticated downloads, expiry, checksum verification and append-only download audit.
- [x] PostgreSQL integration tests for private CSV generation, formula neutralization, download audit immutability, checksum-backed authorization and tampered-object rejection and filesystem cleanup after database rollback.
- [ ] PDF/XLSX formats, cloud object storage and signed download URLs.
- [ ] Guardian/proxy re-verification workflow on the surviving identity and full consent enforcement across every downstream processing path.
- [ ] Broad financial concurrency/failure-recovery suite and complete role-based synthetic UAT.
- [ ] Production identity, secret manager, backup restore drill, monitoring and external approvals.

Do not treat implementation or a passing CI build as permission to process real patient data. The latest branch head must pass CI and the remaining clinical, finance, privacy, security and facility sign-offs must be recorded before go-live.


## Implementation continuation: duplicate merge and audited exports

The following service/API implementations are now present on `phase-1/platform-foundation` (with V40/V41/V42/V43 database write guards):

- `PatientDuplicateMergeService` and `PatientDuplicateMergeController`: duplicate review decisions, merge proposal, independent approval and execution endpoints.
- Merge execution locks both patient records and both active facility-access rows in deterministic order, revalidates access at execution time, transfers supported identifiers and operational patient links in one database transaction, then revokes the source identity's facility access before marking it merged. records row-count provenance in `patient_merge_history`, and marks the source record `MERGED` without deleting it.
- Consent event history, guardian/proxy relationship records and authority evidence, duplicate-review evidence and merge provenance retain source identity references. Relationships and proxy authority are not silently transferred to the survivor; they must be re-verified for the surviving identity. Identifier conflicts or database constraint failures abort the transaction.
- `AuditedReportExportService` and `AuditedReportExportController`: allowlisted `PATIENT_DIRECTORY` CSV generation (active patients by default; other statuses require an explicit filter), minimum-necessary selected columns, purpose capture, private filesystem storage, SHA-256 verification, 24-hour expiry and authenticated download audit events.
- Production Compose now mounts a dedicated private export volume. The API container creates the directory with ownership for its non-root runtime user.
- Governance APIs reject new consent/proxy actions against merged patient records while retaining access to historical consent events. V40/V41 add database triggers that reject new or updated operational rows, duplicate reviews and merge proposals against inactive/merged identities. V42 takes deterministic row locks on every referenced patient identity so concurrent clinical writes serialize safely with a merge. V43 blocks new or reactivated facility access for merged identities while still allowing access revocation.

**API routes**
- `POST /api/v1/facilities/{facilityId}/patient-governance/duplicate-reviews/{reviewId}/decision`
- `POST /api/v1/facilities/{facilityId}/patient-governance/duplicate-reviews/{reviewId}/merge-requests`
- `POST /api/v1/facilities/{facilityId}/patient-governance/merge-requests/{requestId}/approve`
- `POST /api/v1/facilities/{facilityId}/patient-governance/merge-requests/{requestId}/reject`
- `POST /api/v1/facilities/{facilityId}/patient-governance/merge-requests/{requestId}/execute`
- `POST /api/v1/facilities/{facilityId}/report-exports`
- `GET /api/v1/facilities/{facilityId}/report-exports/{exportId}/download`

**Integration coverage added**
- `PatientMergeTransactionIntegrationTest` verifies that a late foreign-key failure rolls back an earlier identifier transfer, leaves the source patient active, rejects new identifiers attached to a merged identity, and verifies a competing patient-linked write cannot race through an in-flight merge.
- `ReportExportAuditIntegrationTest` verifies that export download audit events cannot be updated or deleted.
- `PatientDuplicateMergeServiceIntegrationTest` exercises human review, separate proposer/approver identities, atomic execution, source-access revocation, issued-invoice retention and preserved source provenance against PostgreSQL.
- `AuditedReportExportServiceIntegrationTest` generates a private CSV, verifies formula neutralization and checksum-backed byte delivery, asserts the successful download event, then tampers with the stored object and verifies rejection plus a failure audit event.

**Known limits and release gates**
- CSV is the only enabled export format. PDF/XLSX and object-store signed URLs are not implemented. Expired private objects are purged on subsequent export activity for that facility; production storage lifecycle/backup retention still requires explicit operational policy.
- Export delivery is authenticated through the API; the response contains only checksum-verified bytes, raw storage keys and public file URLs are never returned. Expired-object deletion runs after database commit and is retried on later export activity if cleanup previously failed.
- The merge revokes source facility access but retains the source identity as a redirect/provenance record. Source-linked consent and guardian/proxy authority records are not transferred; these require a governed clinical/legal re-verification policy. All invoices remain linked to the merged source identity to preserve source provenance; issued invoices additionally have database-enforced immutable patient and financial facts. Financial history queries must resolve merged identities without rewriting those documents.
- A broader PostgreSQL service-level concurrency suite, end-to-end synthetic role UAT, backup/restore and external clinical/finance/security approvals remain required.
- These implementations are not production approval. Wait for the latest CI run and review its migration, integration-test and container-build results before considering this milestone complete.


## Implementation continuation: merged-identity history read model

**Committed implementation:** PatientHistoryService, PatientHistoryController and V44 read-path indexes.

The survivor's read model resolves a recursive, facility-scoped chain through patient_merge_history. It includes only:
- The requested active patient identity with active access at the requested facility.
- Source identities connected through recorded merge-history edges at that same tenant and facility.
- Source records that are still marked MERGED and whose merged_into_patient_id matches the recorded merge edge.

It does not change invoice, payment, refund, receipt, encounter, note or source-patient rows to manufacture a combined record. Each returned invoice, payment, refund, receipt, encounter, note and diagnosis retains its original source patient ID where the source record contains that link. The response includes merge-history provenance (source/survivor MRNs, reason, approving/executing actors, timestamp and recorded provenance).

**Read APIs**
- GET /api/v1/facilities/{facilityId}/patients/{patientId}/history/financial requires patient.read and billing.read; returns invoices, invoice lines, payments, refunds, payment receipts and refund receipts.
- GET /api/v1/facilities/{facilityId}/patients/{patientId}/history/clinical requires patient.read and encounter.read; returns appointments, queue tickets, encounters, triage observations, notes, diagnoses, clinical orders and follow-up tasks.

Every request checks active survivor access in the tenant/facility scope and appends a minimized audit event. Source identity IDs are never accepted as an alternate entry point after their access has been revoked. The recursive resolver supports multiple historical merge generations and includes cycle protection. V44 adds indexes for merge-chain traversal and patient-linked history retrieval.

**PostgreSQL integration test**
- PatientHistoryServiceIntegrationTest covers a two-generation merge chain, historical invoice and clinical-note visibility through the active survivor, preservation of the original invoice patient ID, and rejection of an unrelated identity without active facility access.

**Still required**
- Verify the full suite and container build on the latest branch head.
- Add authorization-negative tests for each read permission, facility/tenant isolation fixtures, and broader cross-domain history coverage for records not currently represented in the outpatient read model.
- Review the read model with clinical governance and finance staff before using it for live patient care or reconciliation. Historical source-linked consent and guardian/proxy authority remain governed records and are not implicitly inherited by the survivor.


## Additional audit hardening: row-level clinical reparent provenance

V45 adds append-only patient_merge_record_provenance rows for every appointment, queue ticket, triage observation, encounter, clinical order and follow-up task reparented during an approved merge. The merge service captures the original patient ID and surviving patient ID before changing the operational row, linked to the approved merge request. A later merge generation records another edge; the read model resolves the earliest original identity for each resource while still showing the current survivor-owned record.

The clinical history response now includes the row-level provenance list and uses it to report original source identity/MRN for reparented appointments, queue tickets, triage, encounters, notes, diagnoses, orders and follow-up tasks. Financial documents remain source-linked and are not rewritten. The PostgreSQL integration fixture models two merge generations for one encounter and verifies that its original patient identity remains visible through the final survivor.

Historical merges executed before V45 cannot have per-resource original identity reconstructed if the prior merge already reparented those clinical rows; their aggregate merge history remains available, but row-level source mapping starts with V45 for new merges. Do not infer missing historical mappings.


## Patient chart UI: consolidated history

The patient index opens a longitudinal chart when a patient search result is selected. The chart calls the authorized facility-scoped history endpoints:

- `GET /api/v1/facilities/{facilityId}/patients/{patientId}/history/clinical`
- `GET /api/v1/facilities/{facilityId}/patients/{patientId}/history/financial`

The clinical timeline combines appointments, queue tickets, encounters, triage observations, notes, diagnoses, clinical orders and follow-up tasks, ordered newest first. Identity consolidation history and row-level merge provenance are visible. Records whose source identity differs from the selected survivor display an explicit original-MRN/source-identity label.

The financial ledger displays invoices, line items, payments, refunds, payment receipts and refund receipts, with invoice totals, amount paid and outstanding balances. Invoices linked to a merged source identity are visibly labelled and remain attached to their original patient ID. The UI does not rewrite, reissue or alter financial records.

Clinical and financial data load independently. A user lacking billing permission can still use the clinical timeline; the ledger displays its authorization error without suppressing clinical history. Opening the ledger triggers its separate endpoint call. Refresh reloads the currently displayed history.

Frontend coverage includes chart navigation rendering; CI validates lint, TypeScript, Vitest and the production frontend build. The CI container-image steps may independently fail when Docker Hub rate-limits unauthenticated image pulls; that infrastructure failure does not indicate a frontend source/build failure.


## Patient chart encounter drill-down

- [x] ✓ Selecting an encounter in the patient clinical timeline opens a read-only encounter record panel.
- [x] ✓ The panel groups encounter-linked signed/draft notes, diagnoses, clinical orders and triage observations using their encounter identifiers.
- [x] ✓ Signed note author and signature metadata remain visible; source identity markers are retained for merged-patient records.
- [x] ✓ Linked invoices are loaded from the authorized patient financial history endpoint and filtered to the selected encounter; original patient identity and MRN are shown without rewriting invoice ownership.
- [x] ✓ Encounter-linked merge provenance is shown where returned by the history API.
- [x] ✓ Clinical history read model returns up to 250 resource-linked audit events only when the caller has the separate `audit.read` permission; event actor, action, outcome, reason, correlation ID and timestamp are displayed.
- [ ] ✗ History projection and PostgreSQL integration coverage have been added for explicit queue-ticket/appointment visit linkage. It returns encounter ID/number only when exactly one matching encounter exists; unlinked and ambiguous observations remain unattached. Await a green CI run on the latest branch head before checking this item.
- [ ] ✗ PostgreSQL history integration coverage has been added for queue-linked, appointment-only, unlinked and ambiguous triage observations; only a unique visit match receives an encounter ID/number. Await latest CI verification.
- [ ] ✗ Add a dedicated encounter-detail API contract that returns all linked resources in one authorization-scoped response; verify exact backend field coverage and add PostgreSQL authorization/tenant-boundary tests.
- [ ] ✗ Add PostgreSQL tests proving audit event visibility requires `audit.read`, respects tenant/facility RLS and returns only encounter-linked resource IDs.
- [ ] ✗ Add interaction-level frontend tests for encounter selection, linked resource filtering, financial permission denial and missing provenance.
- [ ] ✗ Clinician and records-officer UAT of the assembled encounter view using synthetic data.

The current drill-down is a read-only aggregation of the clinical and financial history read models. Audit events are independently permission-gated and limited to the linked resources included in the read model. Triage is deliberately not guessed from patient identity alone; encounter-level triage remains blocked until an explicit source relationship is implemented and tested.

## Continuation: consent state foundation

- [x] Purpose/type-specific effective-state read API: future decisions are excluded, expired grants are reported as expired, and equal effective timestamps return AMBIGUOUS rather than granting access.
- [x] Proxy consent capture rechecks the underlying relationship's validity and revocation in addition to authority scope and validity.
- [x] Permission-denial unit test added for effective-state reads.
- [ ] PostgreSQL effective-state tests for future, expired, conflicting and withdrawn decisions, and cross-facility isolation.
- [ ] Define and enforce purpose, scope, policy version and legal basis at each applicable downstream processing boundary. The state lookup is not an authorization decision.
- [ ] Verify representative re-verification and full lifecycle; complete browser interaction and clinical UAT tests.

CI backend image construction now uses the JAR produced by the runner's Maven verify step via the Dockerfile CI target. The default Docker target remains self-contained. Verify the exact branch head in CI before marking this slice verified. Phase 3 remains blocked by the Phase 2 exit gates.
