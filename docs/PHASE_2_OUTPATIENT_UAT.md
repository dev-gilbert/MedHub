# Phase 2 outpatient MVP: synthetic end-to-end UAT

Status: test protocol prepared; **not executed or signed off**. Run only against a disposable test tenant with synthetic patients, users, schedules, orders and payments. Do not use real patient or payment data.

## 1. Test setup

Create one test organization with two active facilities (Facility A and Facility B). Create at least one active department and service point in each facility. Use a test timezone of `Africa/Kigali` and RWF currency.

Invite distinct test identities into Facility A using the system role templates:
- Receptionist: patient registration, appointments and queue operations.
- Triage Nurse: observation recording and triage handoff.
- Clinician: encounter, note signing/amendment, diagnosis and orders.
- Cashier: invoice and manual payment operations.
- Billing Officer: billing policy and reconciliation.
- Facility Administrator: facility configuration, catalog and schedule configuration.

Create a synthetic patient in Facility A. Grant explicit Facility B access only for the cross-facility tests. Configure one PREPAID consultation service and one POSTPAID service. Configure the facility default as PREPAID and allow postpaid override only for a specifically authorized billing administrator.

Use separate browser sessions/tokens for each role. Record the commit SHA, test date, tester, facility, role, request/response correlation ID and result. Never copy clinical content into test evidence.

## 1A. Outpatient role templates and assignment authority

1. Complete organization onboarding and verify the facility has active Receptionist, Triage Nurse, Clinician, Cashier/Billing Officer and Clinical Governance Lead templates.
2. As organization owner, invite a clinician and a clinical governance lead using the explicit clinical/governance template appointment permissions. Confirm the owner does not receive clinical permissions merely by appointing those roles.
3. As facility administrator, invite a receptionist and cashier. Confirm operational template assignment succeeds.
4. As facility administrator, attempt to appoint a clinician or clinical governance lead. Confirm 403 and no invitation is created.
5. Attempt to grant a custom role containing a permission the inviter does not hold. Confirm the permission-ceiling check rejects it.
6. Accept invitations using verified OIDC email and verify only the stored role/facility grant is applied.

Expected evidence: seeded role templates, exact role assignment, inviter authorization decision and invitation audit events.

## 2. Reception, appointments and queue

1. Search by MRN, name, phone and identifier before registration. Confirm exact matches are returned.
2. Register a new synthetic patient. Confirm server-generated MRN and explicit facility access.
3. Attempt a second registration with matching demographics/phone. Confirm HTTP 409 with possible candidates and no second patient record.
4. Open a schedule for a provider/resource with weekday, timezone, effective dates and slot length.
5. Book an appointment inside a valid slot. Confirm appointment number and BOOKED state.
6. Attempt a concurrent overlapping booking against the same provider, resource or service point. Exactly one booking must succeed; the other must receive a conflict. Confirm no duplicate active appointment.
7. Confirm the appointment, check in, and verify exactly one queue ticket is created.
8. Retry check-in. Confirm no duplicate active queue ticket.
9. Progress WAITING → CALLED → IN_SERVICE → COMPLETED. Attempt an invalid transition and confirm HTTP 409 with no state mutation.
10. Cancel an appointment and mark a no-show. Confirm a reason is required and retained.
11. Register a walk-in. Confirm a checked-in appointment and queue ticket are created atomically.
12. Attempt to use a service point or schedule from Facility B. Confirm denial and no cross-facility reference.

Expected evidence: appointment and queue state history, unique ticket/appointment numbers, conflict response, reasoned cancellation/no-show audit events.

## 3. Triage, escalation and handoff

1. Sign in as the facility's Clinical Governance Lead and draft a protocol with code, version, display name, effective dates, approved acuity-code list and governance reason.
2. Sign in as a different Clinical Governance Lead and approve the draft. Confirm the author cannot approve their own draft and the database rejects self-approval.
3. Attempt to edit an approved protocol's code, version, acuity list or effective dates. Confirm the database rejects the mutation. Retire a superseded protocol with a reason and confirm retired protocols cannot be used.
4. Record temperature, blood pressure, pulse, respiratory rate, oxygen saturation, height, weight and pain score using an approved, effective protocol and one of its acuity codes.
5. Submit out-of-range values, an unknown acuity code and systolic pressure less than or equal to diastolic pressure. Confirm validation rejection.
6. Confirm the application does not calculate acuity, diagnose or independently recommend treatment.
7. Attempt escalation without the dedicated permission. Confirm HTTP 403.
8. Escalate with a documented reason and active facility handoff recipient. Confirm an incomplete handoff (missing recipient) is rejected.
9. Sign in as the assigned recipient and acknowledge the handoff. Confirm actor and timestamp are recorded. A different user must not acknowledge another recipient's handoff.
10. Attempt a second acknowledgement or a change to an acknowledged handoff. Confirm rejection.
11. Verify the triage observation remains visible in its patient's facility-scoped history.

Expected evidence: protocol draft, independent approver, immutable approved definition, observation, protocol version, clinician-assigned acuity, escalation reason, recipient, acknowledgement actor/time and audit events. Clinical governance must approve the protocol and acuity use before real care.

## 4. Encounter, notes, diagnoses and orders

1. Start service on the queue ticket and open an encounter for the same patient.
2. Attempt to open an encounter against a queue ticket belonging to another patient or not in service. Confirm rejection.
3. Save a draft history/examination/assessment/plan note.
4. Sign the note as an authorized clinician. Confirm signer and timestamp.
5. Attempt to update or delete the signed note directly through the API/database role. Confirm the database rejects the mutation.
6. Create an amendment linked to the signed note with a specific reason. Sign the amendment. Confirm the original remains unchanged and the new version links to it.
7. Record a primary and secondary diagnosis with code system and display text.
8. Create a service order. Progress REQUESTED → AUTHORIZED → IN_PROGRESS → COMPLETED. Attempt invalid transitions and unauthorized actions.
9. Attempt to complete an encounter with no signed note or with a draft note outstanding. Confirm rejection.
10. Complete the encounter after required clinical documentation is signed. Confirm linked queue and appointment states complete atomically.
11. Attempt cross-facility encounter, note, diagnosis or order access. Confirm denial.

Expected evidence: encounter state, note versions and amendment chain, diagnosis coding, order state history, queue/appointment synchronization and audit events.

### Service catalog and tariff versioning

1. Create a catalog service with department, category, currency, tariff, service billing policy and whether a clinical order is required.
2. Confirm the initial immutable catalog version is created.
3. Create an order and verify it stores the exact service version used.
4. Change the tariff/service definition with a specific reason. Confirm a new version is created and the prior version is closed, not overwritten.
5. Confirm existing orders and invoice lines still reference their original service version and price; new orders use the new version.
6. Attempt to invoice an order-required service without an order. Confirm rejection. Attempt to link another patient's order or an order for a different service. Confirm rejection.
7. Test PREPAID and POSTPAID service versions against the facility billing policy. A PREPAID order must not enter service until its invoice is fully paid when the facility requires payment first.
8. If a tariff override is authorized, confirm the invoice line stores the override reason and actor. Attempt an override without permission or reason. Confirm rejection.
9. Attempt to edit or delete a historical service version. Confirm the database rejects it.

Expected evidence: version 1 and version 2 snapshots, their effective intervals, orders and invoice lines linked to the correct version, override provenance and audit events.

## 5. Billing, prepaid/postpaid and reconciliation

1. Create an invoice for a PREPAID service. Confirm service and tariff snapshots, invoice number, currency, line totals and ISSUED state.
2. Attempt to start the linked clinical order before full payment when payment-before-service is enabled. Confirm HTTP 409; the order must remain AUTHORIZED/SCHEDULED and the clinical encounter must remain intact.
3. Capture a manual payment with an idempotency key. Confirm one payment ledger entry, invoice amount_paid update and one immutable receipt.
4. Retry the exact payment request with the same idempotency key. Confirm the same payment/receipt is returned without a second ledger entry.
5. Reuse the same idempotency key with a different amount or invoice. Confirm conflict.
6. Attempt an overpayment, currency mismatch, duplicate external reference and payment against a draft/void/paid invoice. Confirm rejection.
7. Verify receipt snapshot, receipt number, payment method, amount, currency, invoice reference and issued timestamp.
8. Reverse/refund a posted payment with a reason. Confirm the payment ledger retains the original record, the invoice balance/status is recalculated, and the receipt remains immutable.
9. Attempt to edit an issued invoice line, tariff snapshot, invoice total, currency or patient. Confirm database rejection.
10. Create an authorized POSTPAID service invoice and verify the service can proceed without prepayment only when facility policy permits it.
11. Run reconciliation. Confirm invoice amount_paid equals the sum of POSTED payment ledger entries, and discrepancy list is empty.
12. Create a controlled test discrepancy in a disposable database fixture (never in shared UAT data). Confirm reconciliation reports it and does not silently repair it.
13. Confirm payment failures/reversals never delete, cancel or silently change the clinical order or encounter.

Expected evidence: invoice/line snapshots, payment idempotency, receipt, reversal reason, reconciliation totals and audit events. Payment gateway integration is not part of this UAT and remains disabled until a signed partner contract, sandbox and callback/reconciliation specification exist.

## 6. Follow-up and operational reporting

Use the [Phase 2 metric dictionary](PHASE_2_METRIC_DICTIONARY.md) to interpret report numerator/denominator, event time, current-state behavior, currency and date boundaries.

1. Create follow-up for a patient/encounter with due time, task type, instructions and optional assignee.
2. Attempt to assign a user outside the facility. Confirm rejection.
3. Mark an overdue task and verify OPEN → OVERDUE.
4. Complete an overdue task with completion note. Attempt to complete/cancel it a second time. Confirm rejection.
5. Load the operational report for a bounded date range. Reconcile appointment totals, no-shows, queue counts/wait time, encounter counts, invoices, payments and receivables to source records.
6. Run payment reconciliation for the same period. Verify date boundaries and timezone are explicit.
7. Attempt reports using another facility's ID or a tenant not in the user's memberships. Confirm denial and no leaked aggregate.

Metric definitions:
- Appointment total: appointments with starts_at in the requested half-open interval [from,to).
- No-show rate: NO_SHOW appointments divided by appointments due in that interval; cancelled appointments are reported separately and excluded from the denominator.
- Upcoming appointments: BOOKED or CONFIRMED appointments whose starts_at falls in the interval.
- Queue wait minutes: average called_at minus arrived_at for tickets called during the selected interval; tickets without called_at are excluded.
- Encounter total/completed/active: encounters whose started_at falls in the interval, grouped by current status.
- Invoiced: total of invoices created in the interval excluding DRAFT and VOID.
- Paid: posted-payment balance on invoices created in the interval. Compare separately with posted cash received during the interval because invoice and cash dates differ.
- Receivables: total minus amount_paid for ISSUED and PARTIALLY_PAID invoices created in the interval.

## 7. Security and failure matrix

| Test | Expected result |
|---|---|
| Missing/invalid OIDC identity | 401; no workflow write |
| Missing tenant context | Fail closed; no tenant query/write |
| Missing action permission | 403; no data mutation |
| Patient not explicitly accessible at facility | No read/write |
| Inactive facility/department/service point | Operational action denied |
| Stale/invalid state transition | 409; transaction rolled back |
| Concurrent appointment booking | One success, one conflict for same constrained resource |
| Duplicate queue check-in | No duplicate active queue ticket |
| Duplicate payment idempotency key | Same result only for exact same operation |
| Payment over balance | 409/400; no ledger mutation |
| Signed note update/delete | Database rejects mutation |
| Amendment of a non-latest note version or with a different note type | Rejected; no branching amendment chain |
| Triage protocol self-approval | Database rejects approval |
| Encounter cancellation without reason | 400; no state change |
| Direct appointment/queue cancellation with active encounter | 409; cancel the encounter first |
| Encounter attending clinician outside facility | Rejected; no encounter created |
| Order transition without its action-specific permission | 403; no state change |
| Mutation of an approved triage protocol | Database rejects mutation |
| Triage patient/queue/appointment mismatch | Rejected; no observation write |
| Handoff acknowledgement by a non-recipient | 403; no acknowledgement |
| Historical service tariff mutation/delete | Database rejects mutation |
| Invoice linked to another patient's/service's order | Rejected; no invoice write |
| Issued invoice/line mutation | Database rejects mutation |
| Voiding an invoice with a payment or paid balance | Rejected; invoice remains unchanged |
| Mutation of a voided invoice | Database rejects mutation |
| Price override without permission/reason | 403/400; no invoice write |
| Clinical/billing/report worklist read | Actor-attributed minimized access audit event; no clinical payload stored |
| Receipt update/delete | Database rejects mutation |
| Cross-facility/tenant report | Denied; no aggregate leakage |
| Database/provider failure mid-transaction | Entire workflow transaction rolls back |
| Retry after timeout | Idempotent where an idempotency key exists; otherwise explicit conflict |

## 8. Sign-off

All roles must complete their assigned steps. Attach sanitized test evidence and reconciliation output.

| Role | Tester | Result | Date | Sign-off |
|---|---|---|---|---|
| Reception |  | NOT RUN |  |  |
| Triage / nursing |  | NOT RUN |  |  |
| Clinician |  | NOT RUN |  |  |
| Cashier |  | NOT RUN |  |  |
| Billing / finance |  | NOT RUN |  |  |
| Facility leadership |  | NOT RUN |  |  |
| Security / privacy reviewer |  | NOT RUN |  |  |
| Clinical governance |  | NOT RUN |  |  |

**Exit criteria:** every scenario passes; no unresolved critical/high security defect; payment reconciliation is exact; clinical governance and facility sign-off are recorded; privacy/legal/hosting/operations review is complete. Until then, use synthetic data only.
