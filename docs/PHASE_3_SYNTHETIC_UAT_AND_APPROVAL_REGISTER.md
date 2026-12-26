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
| Laboratory browser interactions | `LaboratoryWorkspace.browser.test.tsx` | Registration, collection, receipt, result draft, verification and recollection interactions |
| Pharmacy prescription lifecycle | `PharmacyWorkflowIntegrationTest` | Independent review, pending/approved cancellation, partial and final dispensing, idempotent retries, cancellation and dispense returns requiring explicit unadministered attestation |
| Pharmacy concurrency and expiry | `PharmacyWorkflowIntegrationTest` | Concurrent stock exhaustion and partial dispensing, expired-lot denial and expiry boundary checks |
| Pharmacy browser interactions | `PharmacyWorkspace.browser.test.tsx`, Playwright `pharmacy-workflow.spec.ts` | Review, partial dispensing, cancellation and return interaction coverage |
| Supplier procurement and receiving | `PharmacySupplyWorkflowIntegrationTest` | Supplier, purchase order, approval, receipt, lot creation and duplicate request protection |
| Inter-facility inventory transfer | `PharmacySupplyWorkflowIntegrationTest` | Paired source/destination ledger movements, balance verification and idempotent retry |
| Stocktake and reconciliation | `PharmacySupplyWorkflowIntegrationTest` | Physical count adjustment, duplicate protection and protected-balance/ledger reconciliation |
| Low-stock and expiry alerts | `PharmacySupplyWorkflowIntegrationTest` | Configured reorder threshold, near-expiry and expired-stock alerts |
| Authorization | Pharmacy authorization and service permission tests | Facility permission checks and tenant-scoped access paths |

**Completed automated CI evidence:** code commit `5c298e2b4108e8069961a43a2ee0b4ee40326658`, workflow run [#1704](https://github.com/dev-gilbert/MedHub/actions/runs/52022109662). Both backend and frontend jobs completed successfully, including PostgreSQL-backed integration tests, frontend lint/type-check/Vitest, Chromium Playwright browser interaction tests, backend and frontend container builds, Compose validation and Keycloak/production configuration checks.

The later commit on this branch updates project documentation only; no application code changed after the tested commit. Failed runs before #1704 are not acceptance evidence.

## 2. Human UAT register

**Status: NOT SIGNED OFF.** Automated synthetic integration tests do not replace staff-led UAT.

| Role / workflow owner | Required scenarios | Approver | Date | Evidence / decision |
|---|---|---|---|---|
| Reception / registration | Patient identity, facility access and order routing | Pending | Pending | Pending |
| Laboratory technologist | Accessioning, collection, receipt, rejection and recollection | Pending | Pending | Pending |
| Laboratory reviewer / pathologist | Result validation, independent verification, amendment and critical-result handling | Pending | Pending | Pending |
| Prescriber / clinician | Prescription authoring, clinical instructions and cancellation | Pending | Pending | Pending |
| Pharmacist | Review, partial/full dispensing, return handling and medication safety | Pending | Pending | Pending |
| Pharmacy stock manager | Suppliers, purchase orders, receiving, transfers, stocktake and reconciliation | Pending | Pending | Pending |
| Finance / facility operations | Inventory valuation, supplier reconciliation and operational close-out | Pending | Pending | Pending |

## 3. Required clinical governance approval

**Status: PENDING**

- **Required approver:** designated clinical governance authority, with laboratory and pharmacy clinical leads.
- **Required evidence:** approved laboratory terminology and specimen protocol; test catalogue, units and reference-range ownership; critical-result thresholds and escalation/acknowledgement policy; prescription dose/route/frequency/duration rules; formulary, allergy and interaction policy; substitution authority; medication administration and returned-medication policy.
- **Decision:** not recorded.
- **Approver name / role:** not supplied.
- **Approval date:** not supplied.
- **Evidence reference:** pending.

No clinical threshold, medication rule, substitution authority or critical-result recipient policy is inferred by the software team.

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
- Critical-result escalation, recipient acknowledgement and clinician review.
- Analyzer adapters, vendor mappings, message validation, retry/dead-letter and contract tests.
- Full prescription dose, route, frequency, duration and signing/authorization governance.
- Authorized medication substitution, patient medication history and medication-administration safety checks.
- Full dispense reversal policy and integration with medication-administration records. Returned stock requires a pharmacist's explicit unadministered attestation; the system cannot independently confirm administration until a medication-administration workflow exists.
- Inventory valuation and supplier integration contracts.

These require clinical policy, external interface specifications or additional engineering before Phase 3 can exit.

## 6. Release decision

Phase 3 remains **ENGINEERING IN PROGRESS** until every required feature, automated verification, human UAT and external approval is evidenced against one exact tested commit.

Phase 2 release/governance gates remain open. The project owner's instruction authorizes Phase 3 engineering work in parallel; it does not waive Phase 2 release requirements.

**Production:** NOT APPROVED.  
**Phase 4:** BLOCKED.  
**Merge to `main`:** not authorized by this register.
