# Phase 3 pharmacy clinical safety review

**Review status:** engineering controls implemented for the listed scope; independent clinical governance approval is still pending.  
**Production decision:** NOT APPROVED.  
**Data used in automated verification:** synthetic only.

## Implemented engineering controls

- Prescription content, patient, encounter, medication, prescribed quantity and prescriber provenance are immutable after creation.
- Prescriber self-review is denied; approval and rejection require an independent reviewer, review note and timestamp.
- Prescription cancellation is limited to unfilled pending or approved prescriptions and records the cancelling actor, timestamp and reason.
- Partial and final dispensing are supported. Every dispense movement is tied to an approved prescription, matching medication and unexpired lot.
- Dispensed quantity is checked against the immutable movement ledger. Database constraints prevent dispensing beyond the outstanding prescribed quantity.
- Duplicate dispensing requests are idempotent. Concurrent dispensing and stock exhaustion are covered by integration tests.
- A dispense return references the original dispense movement, cannot exceed the unreturned quantity, requires a reason and a positive pharmacist attestation that the returned quantity was not administered. Return movements are linked to the original lot and append-only return evidence.
- **Return limitation:** the application does not yet have a medication-administration record. The unadministered check is therefore a staff attestation, not an independently verified clinical fact. The organization must approve this policy before using the return workflow.
- Stock lots carry expiry information; expired lots cannot be dispensed.
- Stock balances are protected by database triggers and reconciled against the append-only movement ledger.
- Supplier, purchase-order approval, goods receiving, inter-facility transfers, stocktakes, configurable low-stock/expiry alerts and reconciliation are implemented with provenance checks.
- Tenant/facility authorization, role templates and audit events cover the implemented pharmacy endpoints.

## Automated verification

Synthetic integration and browser tests cover prescription review, partial/full dispensing, cancellation, dispense returns, expiry, concurrent stock depletion, supplier receiving, stock transfers, stocktakes, reconciliation, stock alerts and facility authorization.

The exact tested commit and successful CI run are recorded in [the Phase 3 synthetic UAT and approval register](PHASE_3_SYNTHETIC_UAT_AND_APPROVAL_REGISTER.md). Automated tests do not constitute clinical approval or an independent security assessment.

## Clinical safety gaps that remain open

- Structured dose, route, frequency, duration and quantity validation.
- Facility formulary governance and medication catalogue approval.
- Allergy and drug-interaction checks.
- High-alert and controlled-medicine workflows.
- Authorized medication substitution and prescriber notification.
- Medication administration records, withheld/refused doses and administration reconciliation.
- A clinically approved policy and workflow for returned medicines, including verification that a returned item was not administered and is eligible for restocking.
- Inventory valuation and supplier financial reconciliation.

These are not marked complete. Clinical thresholds, medication rules and substitution authority must be supplied and approved by the organization's clinical governance authority. They must not be inferred by engineering.

## Required human approvals

1. **Lead pharmacist / pharmacy governance:** approve prescription review, partial dispensing, cancellation, returns and inventory-control policy.
2. **Medical director / clinical governance:** approve prescribing controls, medication safety rules, high-risk medication policy and medication administration scope.
3. **Independent security/privacy assessor:** review tenant isolation, role permissions, RLS, audit evidence, APIs, secrets, dependency/container vulnerabilities, backup/restore and privacy/regulatory controls.
4. **Facility UAT owners:** complete role-based UAT with synthetic data and record results for prescribers, pharmacists, stock managers and finance.

Approver names, dates, decisions and evidence references are intentionally blank until the authorized reviewers provide them.

## Release gate

The pharmacy implementation is an engineering foundation, not a production-ready clinical service. Do not use real patient data or enable production dispensing until the clinical, security/privacy and facility UAT approvals are recorded and the remaining safety requirements are accepted.
