# Phase 3 synthetic UAT and approval register

**Branch:** `phase-1/platform-foundation`  
**Environment:** automated CI with isolated PostgreSQL and synthetic fixtures  
**Patient data:** synthetic only  
**Release status:** NOT APPROVED FOR PRODUCTION  
**Phase 4:** BLOCKED until every Phase 3 exit item and approval is evidenced.

This register separates engineering verification from clinical, privacy, security and facility approval. A passing automated test is not a clinical sign-off.

## 1. Automated synthetic workflow evidence

| Workflow | Automated evidence | Current evidence |
|---|---|---|
| Laboratory order to verified result | `LaboratoryWorkflowIntegrationTest` | Synthetic order registration, collection, receipt, draft, independent verification, amendment and immutable result history |
| Specimen rejection and recollection | `LaboratoryWorkflowIntegrationTest` | Rejection reason and actor recorded; recollection uses a new specimen reference; custody events are append-only and sequenced |
| Laboratory turnaround and queue aging | `LaboratoryWorkflowIntegrationTest` | Facility-scoped 30-day metrics for collection, receipt, verification, open queue and aged requests |
| Laboratory concurrency and authorization | `LaboratoryWorkflowIntegrationTest`, `LaboratoryServiceTest` | Concurrent collection and concurrent result verification are serialized; exactly one verifier finalizes a case; permission checks fail closed; final records cannot be rewritten |
| Laboratory browser interactions | `LaboratoryWorkspace.browser.test.tsx` | Registration, collection, receipt, result draft, verification, recollection and critical-result acknowledgement interactions |
| Critical-result notification and acknowledgement | `LaboratoryWorkflowIntegrationTest`, `LaboratoryWorkspace.browser.test.tsx` | Manually flagged or threshold-triggered critical result creates an in-app notification for the ordering clinician; only that clinician can acknowledge; acknowledgement history is immutable |
| Versioned laboratory catalogue | `LaboratoryWorkflowIntegrationTest`, `LaboratoryWorkspace.browser.test.tsx` | Facility test versions are pinned to cases; draft/approve/retire lifecycle enforces independent verifier approval and immutable approved content |
| Numeric laboratory result validation | `LaboratoryWorkflowIntegrationTest`, `LaboratoryWorkspace.browser.test.tsx` | Numeric values require the catalogue unit; approved reference and critical thresholds determine result flags; critical values trigger notification; amendments retain range snapshots |
| Pharmacy prescription lifecycle | `PharmacyWorkflowIntegrationTest` | Independent review, pending/approved cancellation, partial and final dispensing, idempotent retries, cancellation and dispense returns requiring explicit unadministered attestation |
| Prescription directions and signature provenance | `PharmacyWorkflowIntegrationTest`, `PharmacyWorkspace.browser.test.tsx` | New prescriptions require prescriber-authored dose, route, frequency and duration; signed user/time and directions are immutable |
| Medication administration record | `PharmacyWorkflowIntegrationTest`, `PharmacyWorkspace.browser.test.tsx` | Append-only ADMINISTERED, NOT_GIVEN and HELD events; prescribed-route, lot-expiry, active-patient and remaining-quantity checks; patient history displays administration events |
| Prescriber-approved substitution | `PharmacyWorkflowIntegrationTest`, `PharmacyWorkspace.browser.test.tsx` | Pharmacist requests a substitute; only the original prescriber may approve/reject; dispensing is constrained to the approved substitute and records decision/dispense provenance |
| Pharmacy concurrency and expiry | `PharmacyWorkflowIntegrationTest` | Concurrent stock exhaustion and partial dispensing, expired-lot denial and expiry boundary checks |
| Pharmacy browser interactions | `PharmacyWorkspace.browser.test.tsx`, Playwright `pharmacy-workflow.spec.ts` | Review, partial dispensing, cancellation and return interaction coverage |
| Supplier procurement and receiving | `PharmacySupplyWorkflowIntegrationTest` | Supplier, purchase order, approval, receipt, lot creation and duplicate request protection |
| Inter-facility inventory transfer | `PharmacySupplyWorkflowIntegrationTest` | Paired source/destination ledger movements, balance verification, cost-basis transfer and idempotent retry |
| Stocktake and reconciliation | `PharmacySupplyWorkflowIntegrationTest` | Physical count adjustment, duplicate protection and protected-balance/ledger reconciliation |
| Inventory valuation | `PharmacySupplyWorkflowIntegrationTest`, `PharmacySupplyWorkspace.browser.test.tsx` | Immutable movement cost snapshots, moving weighted-average valuation across supplier receipts, stocktakes and transfers; unknown-cost stock is explicitly reported as unvalued |
| Inventory receiving concurrency | `PharmacySupplyWorkflowIntegrationTest` | Concurrent duplicate goods receipts with the same idempotency key resolve to one receipt and one stock posting |
| Low-stock and expiry alerts | `PharmacySupplyWorkflowIntegrationTest` | Configured reorder threshold, near-expiry and expired-stock alerts |
| Queue concurrency and lifecycle | `QueueConcurrencyIntegrationTest` | Concurrent workers cannot both claim the same ticket transition; terminal queue states cannot be reactivated |
| Purpose-specific secondary-use consent | `AuditedReportExportServiceIntegrationTest`, `ConsentStateIntegrationTest` | Research exports require current DATA_PROCESSING/RESEARCH consent with field-scoped coverage; download rechecks consent and facility access; withdrawal revokes the export, records the denial and deletes the private file |
| Authorization | Pharmacy authorization and service permission tests | Facility permission checks and tenant-scoped access paths |

**Completed automated CI evidence:** code commit `6fb5e33cfa775d7c715bcf3434f44d2a86cdf003`, workflow run [#1818](https://github.com/dev-gilbert/MedHub/actions/runs/52028531764). Both backend and frontend jobs completed successfully, including PostgreSQL-backed integration tests, frontend lint/type-check/Vitest, browser interaction tests, backend and frontend container builds, Compose validation and Keycloak/production configuration checks. This run includes the laboratory catalogue and numeric-threshold tests, medication administration and substitution lifecycle tests, inventory valuation tests, and the existing concurrency and lifecycle suites.

Failed intermediate runs are not acceptance evidence. This evidence is pinned to the exact tested commit; subsequent code changes require a new green run.

## 2. Human UAT register

**Status: NOT SIGNED OFF.** Automated synthetic integration tests do not replace staff-led UAT. Include a synthetic secondary-use export: grant field-scoped research consent, generate the export, withdraw consent before download, and verify that download is denied and the private file is invalidated.

| Role / workflow owner | Required scenarios | Approver | Date | Evidence / decision |
|---|---|---|---|---|
| Reception / registration | Patient identity, facility access, appointments, queue check-in and order routing | Pending | Pending | Pending |
| Nursing / triage | Queue handoff, triage observations, encounter linkage and medication administration events | Pending | Pending | Pending |
| Laboratory technologist | Accessioning, collection, receipt, rejection and recollection | Pending | Pending | Pending |
| Laboratory reviewer / pathologist | Result validation, catalogue approval, reference/critical threshold approval, independent verification, amendment and critical-result acknowledgement | Pending | Pending | Pending |
| Prescriber / clinician | Prescription authoring, signed dose/route/frequency/duration directions, critical-result acknowledgement, substitution approval/rejection and cancellation | Pending | Pending | Pending |
| Pharmacist | Review, partial/full dispensing, substitution request, dispense returns and MAR-aware stock controls | Pending | Pending | Pending |
| Nursing staff | Administration, held/not-given events, prescribed-route checks and patient-history verification | Pending | Pending | Pending |
| Pharmacy stock manager | Suppliers, purchase orders, receiving, transfers, stocktake and reconciliation | Pending | Pending | Pending |
| Finance / facility operations | Inventory valuation, supplier reconciliation and operational close-out | Pending | Pending | Pending |
| Privacy / data protection officer | Research-export purpose, consent scope, withdrawal-before-download behavior, retention and secondary-use authorization | Pending | Pending | Pending |
| Facility manager / UAT coordinator | End-to-end acceptance across reception, nursing, clinicians, laboratory, pharmacy and finance; incident and downtime workflow; final facility go-live recommendation | Pending | Pending | Pending |

## 3. Required clinical governance approval

**Status: PENDING**

- **Required approver:** designated clinical governance authority, with laboratory and pharmacy clinical leads.
- **Required evidence:** approved laboratory terminology and specimen protocol; facility test catalogue, units, reference ranges and critical thresholds; response windows, backup recipients and escalation policy; prescription dose/route/frequency/duration rules; formulary/equivalence policy; allergy and interaction policy; substitution authority; medication-administration and returned-medication policy.
- **Decision:** not recorded.
- **Approver name / role:** not supplied.
- **Approval date:** not supplied.
- **Evidence reference:** pending.

The software can automatically flag numeric results against an independently approved catalogue threshold and routes critical results to the ordering clinician for in-app acknowledgement. Facility governance must still approve the actual test values, response windows, backup recipients, escalation and external delivery. Per-prescription substitution requires approval by the original prescriber; the software does not infer therapeutic equivalence or dose conversion.

## 4. Required independent security and privacy approval

**Status: PENDING**

- **Required approver:** independent security/privacy assessor and the organization's designated privacy/security owner.
- **Required evidence:** tenant and facility isolation assessment; authorization and privilege review; PostgreSQL RLS and audit review; application/API security testing; dependency and container vulnerability review; secrets and identity configuration; backup/restore and incident-response evidence; privacy/data-retention and Rwanda regulatory review.
- **Decision:** not recorded.
- **Assessor / role:** not supplied.
- **Assessment date:** not supplied.
- **Evidence reference:** pending.

Automated authorization tests and CI checks are engineering evidence only. They do not constitute an independent assessment.

## 5. Remaining Phase 3 engineering dependencies

The following requirements have been re-assessed against the current Phase 3 branch.

### Implemented engineering foundations

- **Laboratory panels and unit conversion:** backend schema and APIs now support versioned panel definitions, independent panel approval, and independently approved per-test unit conversions. Numeric analyzer/manual values are converted to the approved catalogue unit before threshold evaluation. Facility catalogue population, clinical approval, precision/rounding policy review, and browser workflows remain open.
- **Critical-result escalation:** backend schema and APIs now support facility response windows, independent policy approval, active facility-member backup recipients, scheduled escalation levels, in-app delivery timestamps, backup acknowledgement, and exhaustion tracking. The worker runs only in the isolated `worker` profile and remains disabled by default. Facility policy approval, worker deployment/enablement, and external SMS/email/push delivery are still open.
- **Analyzer intake:** a canonical adapter boundary now supports adapter registration, approved test-code mappings, idempotent message intake, specimen/catalogue matching, review queues, immutable message payloads, and audited acceptance/rejection. Vendor-specific protocol adapters, credentials, retry/dead-letter handling, vendor contract tests, and browser review workflows remain open.
- **Pharmacy safety governance:** backend APIs and workspace flows now support medication-specific allergy capture/resolution, versioned facility formulary decisions, medication-pair interaction rules, and independently approved single/daily dose limits. Prescription creation enforces approved formulary decisions, active recorded allergies, approved interaction pairs, and structured dose/frequency/duration when a dose limit exists. These are facility-configured rules, not an inferred drug database; ingredient-level cross-reactivity, external drug knowledge-base integration, and pharmacist override workflows remain open.
- **Existing pharmacy/inventory controls:** prescription review, prescriber-approved substitution, medication administration records, supplier receiving, transfers, stocktakes, ledger reconciliation, and inventory valuation remain implemented as documented in the pharmacy review.

### Remaining engineering and external dependencies

- **Prescription safety extensions:** ingredient-level allergy cross-reactivity, external drug knowledge-base integration, pharmacist override/review workflows, and governed high-alert/controlled-medicine workflows remain open. Existing substitution approval does not establish therapeutic equivalence.
- **Medication returns:** quarantine-first return handling is now implemented. Returned items do not increase available stock by default. Restocking requires an approved facility policy, sealed/unopened condition, required storage-integrity confirmation, unexpired lot, and a different authorized pharmacist from the original dispenser. Opened, damaged, temperature-exposed, and unknown-condition returns remain quarantined. Facility policy configuration and operational UAT evidence are still required.
- **Supplier interfaces:** vendor-specific procurement integrations require supplier specifications and credentials. The internal supplier, purchase order, receiving, transfer, stocktake, reconciliation, and valuation workflows are implemented.
- **Analyzer vendor integration:** vendor message formats, test-code dictionaries, analyzer credentials, retry limits, and operational recovery policies require the selected analyzer vendor's interface specifications.
- **Clinical configuration:** no clinical values, response windows, formulary entries, dose limits, or interaction rules are inferred by engineering. They must be populated and approved by the facility's authorized clinical governance authority.
- **Browser and end-to-end verification:** new panel, conversion, analyzer-review, and escalation workflows still require role-based browser coverage and synthetic cross-module UAT.

These items remain open and must be completed and evidenced before Phase 3 can exit.

## 6. Release decision

Phase 3 remains **ENGINEERING IN PROGRESS** until every required feature, automated verification, human UAT and external approval is evidenced against one exact tested commit.

Phase 2 release/governance gates remain open. The project owner's instruction authorizes Phase 3 engineering work in parallel; it does not waive Phase 2 release requirements.

**Production:** NOT APPROVED.  
**Phase 4:** BLOCKED.  
**Merge to `main`:** not authorized by this register.
