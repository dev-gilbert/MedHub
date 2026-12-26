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
| Laboratory concurrency and authorization | `LaboratoryWorkflowIntegrationTest`, `LaboratoryServiceTest` | Concurrent collection is serialized; permission checks fail closed; final records cannot be rewritten |
| Laboratory browser interactions | `LaboratoryWorkspace.browser.test.tsx` | Registration, collection, receipt, result draft, verification, recollection and critical-result acknowledgement interactions |
| Critical-result notification and acknowledgement | `LaboratoryWorkflowIntegrationTest`, `LaboratoryWorkspace.browser.test.tsx` | Manually flagged critical result creates an in-app notification for the ordering clinician; only that clinician can acknowledge; acknowledgement history is immutable |
| Pharmacy prescription lifecycle | `PharmacyWorkflowIntegrationTest` | Independent review, pending/approved cancellation, partial and final dispensing, idempotent retries, cancellation and dispense returns requiring explicit unadministered attestation |
| Prescription directions and signature provenance | `PharmacyWorkflowIntegrationTest`, `PharmacyWorkspace.browser.test.tsx` | New prescriptions require prescriber-authored dose, route, frequency and duration; signed user/time and directions are immutable |
| Pharmacy concurrency and expiry | `PharmacyWorkflowIntegrationTest` | Concurrent stock exhaustion and partial dispensing, expired-lot denial and expiry boundary checks |
| Pharmacy browser interactions | `PharmacyWorkspace.browser.test.tsx`, Playwright `pharmacy-workflow.spec.ts` | Review, partial dispensing, cancellation and return interaction coverage |
| Supplier procurement and receiving | `PharmacySupplyWorkflowIntegrationTest` | Supplier, purchase order, approval, receipt, lot creation and duplicate request protection |
| Inter-facility inventory transfer | `PharmacySupplyWorkflowIntegrationTest` | Paired source/destination ledger movements, balance verification, cost-basis transfer and idempotent retry |
| Stocktake and reconciliation | `PharmacySupplyWorkflowIntegrationTest` | Physical count adjustment, duplicate protection and protected-balance/ledger reconciliation |
| Inventory valuation | `PharmacySupplyWorkflowIntegrationTest`, `PharmacySupplyWorkspace.browser.test.tsx` | Immutable movement cost snapshots, moving weighted-average valuation across supplier receipts, stocktakes and transfers; unknown-cost stock is explicitly reported as unvalued |
| Low-stock and expiry alerts | `PharmacySupplyWorkflowIntegrationTest` | Configured reorder threshold, near-expiry and expired-stock alerts |
| Authorization | Pharmacy authorization and service permission tests | Facility permission checks and tenant-scoped access paths |

**Completed automated CI evidence:** code commit `84852cf91338c957f1b8017927945819225dacab`, workflow run [#1765](https://github.com/dev-gilbert/MedHub/actions/runs/52026224223). Both backend and frontend jobs completed successfully, including PostgreSQL-backed integration tests, frontend lint/type-check/Vitest, Chromium browser interaction tests, backend and frontend container builds, Compose validation and Keycloak/production configuration checks. This run includes the concurrency, lifecycle, critical-result, prescription-direction, medication-history and inventory-valuation tests listed above.

Failed intermediate runs are not acceptance evidence. This evidence is pinned to the exact tested commit; subsequent code changes require a new green run.

## 2. Human UAT register

**Status: NOT SIGNED OFF.** Automated synthetic integration tests do not replace staff-led UAT.

| Role / workflow owner | Required scenarios | Approver | Date | Evidence / decision |
|---|---|---|---|---|
| Reception / registration | Patient identity, facility access and order routing | Pending | Pending | Pending |
| Laboratory technologist | Accessioning, collection, receipt, rejection and recollection | Pending | Pending | Pending |
| Laboratory reviewer / pathologist | Result validation, independent verification, amendment, critical-result designation and in-app acknowledgement workflow | Pending | Pending | Pending |
| Prescriber / clinician | Prescription authoring, signed dose/route/frequency/duration directions, critical-result acknowledgement and cancellation | Pending | Pending | Pending |
| Pharmacist | Review, partial/full dispensing, return handling and medication safety | Pending | Pending | Pending |
| Pharmacy stock manager | Suppliers, purchase orders, receiving, transfers, stocktake and reconciliation | Pending | Pending | Pending |
| Finance / facility operations | Inventory valuation, supplier reconciliation and operational close-out | Pending | Pending | Pending |

## 3. Required clinical governance approval

**Status: PENDING**

- **Required approver:** designated clinical governance authority, with laboratory and pharmacy clinical leads.
- **Required evidence:** approved laboratory terminology and specimen protocol; test catalogue, units and reference-range ownership; critical-result thresholds, response windows, backup recipients and escalation policy; prescription dose/route/frequency/duration rules; formulary, allergy and interaction policy; substitution authority; medication-administration and returned-medication policy.
- **Decision:** not recorded.
- **Approver name / role:** not supplied.
- **Approval date:** not supplied.
- **Evidence reference:** pending.

The software routes a manually flagged critical result to the ordering clinician for in-app acknowledgement. Facility governance must approve clinical thresholds, backup recipients, response windows, escalation and external delivery. No numeric thresholds, medication rules or substitution authority are inferred by the software team.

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

The following requirements are not represented as complete:

- Versioned laboratory test catalogue, panels, units and clinically approved reference ranges.
- Facility-approved critical-result thresholds, response windows, backup recipients, external delivery channels and escalation policy. The in-app notification and ordering-clinician acknowledgement workflow is implemented; clinical thresholds and escalation policy are not.
- Analyzer adapters, vendor mappings, message validation, retry/dead-letter and vendor contract tests.
- Authorized medication substitution with an approved formulary/equivalence rule and prescriber/pharmacist authorization workflow.
- Medication-administration records and clinical administration safety checks. Patient medication history, signed prescription directions and dispense/return facts are queryable; administration events are not yet recorded.
- Full dispense reversal policy and integration with medication-administration records. Returned stock still requires a pharmacist's explicit unadministered attestation; the system cannot independently confirm administration until a medication-administration workflow exists.
- Supplier integration contracts and external procurement interfaces.

These require approved clinical policy, external interface specifications or additional engineering before Phase 3 can exit.

## 6. Release decision

Phase 3 remains **ENGINEERING IN PROGRESS** until every required feature, automated verification, human UAT and external approval is evidenced against one exact tested commit.

Phase 2 release/governance gates remain open. The project owner's instruction authorizes Phase 3 engineering work in parallel; it does not waive Phase 2 release requirements.

**Production:** NOT APPROVED.  
**Phase 4:** BLOCKED.  
**Merge to `main`:** not authorized by this register.
