# MedHub Phase 2: synthetic role-based UAT runbook

**Environment:** isolated UAT deployment and disposable PostgreSQL database.  
**Data:** synthetic people, synthetic identifiers, synthetic appointments and synthetic payments only.  
**Timezone/currency:** `Africa/Kigali` / `RWF`.  
**Status:** prepared protocol; execution and signatures must be completed by the facility team.

## 1. Run control

Before testing, record:
- Release commit SHA and database migration version.
- UAT environment URL and deployment identifier.
- Test organization and facility identifiers.
- Tester names, assigned roles and separate login identities.
- Test start/end time and timezone.
- Test run identifier and evidence location.

Reset the disposable database before each full run. Never use production exports or real patient information to populate UAT.

## 2. Synthetic scenario

Create a fictional organization named **Imanzi Demo Health Network** with:
- Facility A: **Imanzi Central Clinic**.
- Facility B: **Imanzi East Clinic**.
- Receptionist A, Nurse A, Clinician A, Cashier A, Finance Reviewer A and Facility Administrator A.
- A separate Clinical Governance Lead and independent approver.
- Synthetic patients: Patient Alpha, Patient Beta and Patient Gamma.
- A PREPAID consultation and a POSTPAID service.
- One exclusive provider schedule and one capacity-limited resource schedule.

Use fictional contact values from reserved test domains/numbers. Clearly prefix all identifiers with `UAT-`.

## 3. Reception journey

1. Search Patient Alpha by MRN, name, phone and identifier.
2. Register Patient Beta and verify the server-generated MRN.
3. Attempt duplicate registration for Patient Beta; verify HTTP 409 and no second patient.
4. Open a duplicate-review case with a reason.
5. Book Patient Alpha into an available slot.
6. Attempt two simultaneous bookings for the same exclusive slot from independent sessions. Exactly one must succeed.
7. Confirm appointment, check in and verify one queue ticket.
8. Retry check-in and confirm no duplicate ticket.
9. Register Patient Gamma as a walk-in and verify appointment plus queue creation are atomic.
10. Cancel a test appointment with a reason and verify immutable state history.

Evidence: sanitized request IDs, state history, conflict response and database assertions. Do not include clinical note text.

## 4. Nursing journey

1. Open the waiting queue and select the correct patient.
2. Record synthetic observations with units.
3. Select an approved protocol version and clinician-assigned acuity code.
4. Submit invalid ranges and inconsistent blood pressure; verify rejection.
5. Escalate with a reason and assign a named handoff recipient.
6. Attempt acknowledgement as a different user; verify rejection.
7. Acknowledge as the assigned recipient; verify actor and timestamp.
8. Verify no application-generated diagnosis or autonomous acuity recommendation appears.

Evidence: protocol version, observation ID, validation outcomes and handoff audit references.

## 5. Clinician journey

1. Start the queue ticket and open an encounter for the same patient.
2. Attempt a mismatched patient/queue combination; verify rejection.
3. Create a draft note, save it, and verify it remains unsigned.
4. Sign the note and verify signer/time.
5. Attempt direct update/delete of the signed note; verify rejection.
6. Create and sign a reasoned amendment. Confirm the original version remains unchanged.
7. Add primary and secondary diagnoses from the facility-approved terminology catalogue.
8. Create a service order and exercise each permitted lifecycle transition.
9. Attempt encounter completion with unsigned documentation; verify rejection.
10. Complete the encounter and verify linked queue/appointment state consistency.
11. Create a follow-up, assign it to an authorized facility user, and complete it.

Evidence: encounter state, signed-note metadata, amendment chain, terminology code/version and order/follow-up state history. Do not export note content.

## 6. Cashier journey

Use a deterministic test tariff, for example RWF 10,000 for the consultation.

1. Create and issue an invoice with immutable line/tariff snapshot.
2. Attempt to start the PREPAID order before payment; verify the configured payment gate.
3. Capture RWF 6,000 with a unique idempotency key.
4. Retry the exact request; verify the original payment and receipt are returned.
5. Reuse the key with a different amount; verify conflict.
6. Capture the remaining RWF 4,000 with a new key.
7. Verify the invoice is fully paid and the receipt is immutable.
8. Refund RWF 2,000 with a reason and a unique refund idempotency key.
9. Retry the refund request; verify no duplicate refund.
10. Attempt a refund exceeding the remaining refundable amount; verify rejection.
11. Verify clinical order/encounter state is not silently rewritten by payment/refund operations.

Expected arithmetic:

| Event | Amount (RWF) | Net paid (RWF) | Outstanding (RWF) |
|---|---:|---:|---:|
| Invoice issued | 10,000 | 0 | 10,000 |
| First payment | 6,000 | 6,000 | 4,000 |
| Second payment | 4,000 | 10,000 | 0 |
| Refund posted | -2,000 | 8,000 | 2,000 |

Finance must independently confirm this ledger arithmetic against the persisted payment/refund entries. This example is a test fixture, not a tariff recommendation.

## 7. Finance journey and concurrency

1. Run invoice-level reconciliation for the test invoice.
2. Verify gross due = RWF 10,000, posted payments = RWF 10,000, refunds = RWF 2,000, net paid = RWF 8,000 and outstanding = RWF 2,000.
3. Compare invoice-cohort reports separately from cash-period reports.
4. Verify method/currency/facility breakdowns and receipt sequence.
5. Run two concurrent payment requests against a fixture with only RWF 5,000 remaining. Total posted amount must never exceed the balance.
6. Run concurrent refund requests against one payment. Successful cumulative refunds must never exceed the original posted payment.
7. Race invoice void against payment. The resulting state must be valid and auditable, never both a void invoice and a newly posted payment.
8. Introduce a controlled discrepancy only in an isolated fixture; verify it is reported, not silently corrected.
9. Export the reconciliation evidence and verify its checksum and audit record once audited export is implemented.

Finance sign-off requires zero unexplained discrepancy and the exact tested commit SHA.

## 8. Patient identity, guardian/proxy and consent

1. Open a duplicate-review case for two synthetic patients.
2. Record NOT_DUPLICATE and verify neither record is changed.
3. Open a second case, confirm duplicate and propose a merge.
4. Attempt self-approval; verify rejection.
5. Approve with a different authorized reviewer and execute once.
6. Verify the surviving MRN, old MRN alias, linked-record counts and merge provenance.
7. Retry execution; verify idempotent behavior.
8. Add a contact-only guardian/representative and verify no chart access.
9. Add a verified proxy with appointment-only scope and verify appointment actions work while clinical record access is denied.
10. Expire/revoke the proxy and verify all proxy access is denied.
11. Capture consent, refusal and withdrawal events for separate purposes. Verify prior events remain visible and withdrawal takes effect for the relevant optional processing.
12. Attempt consent capture by an unverified representative; verify rejection.

Do not use real identity documents or actual family information.

## 9. Audited report export

1. Run an authorized operational report for a bounded interval.
2. Request export with a documented purpose and allowed columns.
3. Verify tenant/facility authorization is re-evaluated at generation and download.
4. Verify PHI-minimized columns, masking, file expiry and checksum.
5. Attempt cross-facility, expired-link and revoked-user downloads; each must fail.
6. Confirm export audit event contains requester, purpose, report type, filters, row count, checksum, expiry and download actor/time, but no file contents or secrets.

## 10. Role sign-off

| Role | Required evidence | Tester | Result | Date | Signature |
|---|---|---|---|---|---|
| Reception | Search, registration, booking, walk-in, queue | | NOT RUN | | |
| Nursing | Observations, protocol, escalation, handoff | | NOT RUN | | |
| Clinician | Encounter, notes, amendments, diagnoses, orders | | NOT RUN | | |
| Cashier | Invoice, payment, receipt, refund | | NOT RUN | | |
| Finance | Ledger reconciliation and concurrency | | NOT RUN | | |
| Facility administrator | Configuration, access, worklists | | NOT RUN | | |
| Clinical governance | Protocol and terminology approval | | NOT RUN | | |
| Security/privacy | Independent review and evidence | | NOT RUN | | |
| Facility leadership | Go-live decision | | NOT RUN | | |

## 11. Defect severity and exit

- **Critical:** cross-tenant/facility disclosure, unauthorized clinical action, corrupted signed record, duplicate/overstated financial posting, lost audit trail. Stop UAT; no-go.
- **High:** authorization bypass, unsafe lifecycle transition, incorrect balance, broken consent/proxy restriction, export disclosure. No-go until fixed and retested.
- **Medium/Low:** usability or non-sensitive reporting defect with documented workaround and owner.

Exit only when all required scenarios pass, finance signs exact reconciliation, clinical governance signs protocols/terminology, independent security/privacy review closes critical/high findings, and facility leadership records approval.
