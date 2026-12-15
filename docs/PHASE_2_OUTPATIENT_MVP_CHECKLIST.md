# Phase 2 outpatient MVP implementation checklist

**Working branch:** phase-1/platform-foundation  
**Status:** In progress. Do not process live patient data.  
**Rule:** checked means implemented and verified by repository tests; planned/schema-only work remains unchecked.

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
- [ ] ✗ V24 role-permission trigger migration must pass branch-head PostgreSQL CI; schema has not yet been independently reviewed.
- [ ] ✗ Add trigger-level validation for every state transition and signed-note amendment chain.
- [ ] ✗ Add PostgreSQL negative tests for every new table, tenant and facility boundary.
- [ ] ✗ Add concurrency tests for number allocation, booking and payment posting.

## 2.2 Patient administration / MPI
- [x] ✓ Facility-scoped patient search API with name, MRN, phone and identifier search; searches are audited without persisting search terms.
- [x] ✓ Patient registration API with server-generated facility MRN and normalized optional identifier.
- [x] ✓ Registration rejects likely exact demographic/phone duplicates and returns candidate records for human review.
- [x] ✓ Explicit duplicate-review opening API with reason and audit event.
- [ ] ✗ Duplicate review decision, approval, escalation and merge API.
- [x] ✓ Explicit patient facility-access grant/revoke API with reason, facility authorization and active-work revocation guard.
- [ ] ✗ Guardian/proxy lifecycle, consent capture/withdrawal and patient identifier management APIs.
- [x] ✓ Patient frontend search and registration workspace integrated into facility portal.
- [ ] ✗ Duplicate review decision, approval and merge screens.
- [x] ✓ Patient service unit tests cover missing tenant context, missing permission and invalid search terms.
- [ ] ✗ Patient API PostgreSQL integration tests, access audit review and clinical records provenance tests.

## 2.3 Scheduling and queue
- [x] ✓ Database schema for schedules, appointments, walk-ins, check-in, queue lifecycle and concurrency indexes.
- [ ] ✗ Schedule/resource availability API and configurable double-booking policy.
- [ ] ✗ Appointment booking/reschedule/cancel/no-show/check-in service and API.
- [ ] ✗ Walk-in and queue transition service/API with atomic ticket numbering.
- [ ] ✗ Scheduling/queue UI and role-scoped worklists.
- [ ] ✗ Slot-race, queue-state, retry/idempotency and cross-facility tests.

## 2.4 Triage and encounter
- [x] ✓ Triage observation schema with units/range checks and clinician handoff fields.
- [x] ✓ Encounter, note version, diagnosis and follow-up schema.
- [x] ✓ Signed note immutability trigger.
- [ ] ✗ Clinically approved facility triage protocol configuration and governance workflow.
- [ ] ✗ Observation, escalation and handoff API/UI.
- [ ] ✗ Encounter open/close, note draft/sign/amend and diagnosis APIs/UI.
- [ ] ✗ Follow-up task lifecycle API/UI.
- [ ] ✗ Clinician-approved terminology and clinical safety tests.

## 2.5 Service catalog and orders
- [x] ✓ Service catalog and facility/service billing-policy schema.
- [x] ✓ Clinical order state and encounter linkage schema.
- [ ] ✗ Catalog CRUD, tariff versioning and policy configuration API/UI.
- [ ] ✗ Order create/authorize/schedule/cancel/complete service and UI.
- [ ] ✗ Validate payment policy independently from clinical order state.
- [ ] ✗ Order/catalog authorization and state transition tests.

## 2.6 Billing, manual payment and receipts
- [x] ✓ Invoice, immutable line snapshot, manual payment and idempotency schema.
- [ ] ✗ Invoice creation/issue/void and balance calculation service/API.
- [ ] ✗ Facility default and service override prepaid/postpaid policy enforcement.
- [ ] ✗ Manual payment capture, reversal/refund, receipt number and printable receipt.
- [ ] ✗ Daily cashier reconciliation and finance reports.
- [ ] ✗ Duplicate/concurrent payment, overpayment, reversal and ledger reconciliation tests.
- [ ] ✗ No payment gateway until partner contract and sandbox access are confirmed.

## 2.7 Reports, UAT and release gates
- [ ] ✗ Metric dictionary with numerator, denominator, time zone, source and freshness.
- [ ] ✗ Tenant/facility-scoped operational dashboard and audited exports.
- [ ] ✗ End-to-end synthetic outpatient UAT journey.
- [ ] ✗ Reception, nursing, clinician and cashier/finance UAT sign-off.
- [ ] ✗ Independent security/privacy review and cross-tenant/facility test report.
- [ ] ✗ Backup/restore and operational recovery drill.
- [ ] ✗ Clinical governance approval for triage and terminology.
- [ ] ✗ Hosting, legal, regulatory, retention and data-processing approval.
- [ ] ✗ Production identity/MFA, secrets, monitoring, alerting, incident response and support access gates.

## Deferred beyond outpatient MVP
- Inpatient/ADT/nursing, laboratory analyzer interfaces, imaging/PACS/DICOM, medication/pharmacy, inventory/procurement, claims/insurer integrations, documents/object storage, FHIR/HL7 partner connectors and patient portal.
- These domains have contracts in PHASE_2_OUTPATIENT_MVP.md but are not represented as implemented features.

**Exit rule:** Phase 2 is not complete until end-to-end UAT, financial reconciliation, tenant/facility security tests, clinical governance and all operational/legal gates are signed. Synthetic data only until then.
