# Phase 2 outpatient metric dictionary

All report queries require an authenticated actor, active tenant context, facility scope and `report.read` permission. All timestamps are ISO-8601 instants; callers must supply explicit offsets. Report ranges are half-open: `[from,to)`, and limited to 93 days. Reports never combine facilities unless a future explicitly authorized organization-level report is introduced.

| Metric | Definition | Time basis |
|---|---|---|
| Appointments total | Count of appointments whose `starts_at` is within the selected range. | Appointment start |
| No-shows | Count of appointments in `NO_SHOW` state whose start is in range. | Appointment start |
| No-show rate | No-shows divided by appointments due excluding cancellations, multiplied by 100. Null if the denominator is zero. | Appointment start |
| Cancelled appointments | Count of `CANCELLED` appointments whose start is in range. Report separately, not as no-shows. | Appointment start |
| Upcoming appointments | Appointments in `BOOKED` or `CONFIRMED` state whose start is in range at query time. | Appointment start and current state |
| Queue waiting/called/in service | Current queue-state counts for tickets whose arrival is in range. | Queue arrival and current state |
| Average queue wait | Average elapsed minutes from `arrived_at` to first `called_at`, for tickets whose `called_at` is in range. Uncalled tickets are excluded. | First call time |
| Triage observations | Count of observations recorded in range. | Observation timestamp |
| Triage escalations | Count of observations with an escalation reason recorded in range. | Observation timestamp |
| Pending handoffs | Count of observations recorded in range with an assigned handoff and no acknowledgement at query time. | Observation timestamp and current state |
| Encounters total/completed/active | Count of encounters whose start is in range, grouped by current status. | Encounter start and current state |
| Orders total/requested/authorized/in progress/completed/cancelled or rejected | Count of orders created in range, grouped by current state. | Order creation and current state |
| Invoiced | Sum of invoice totals for invoices created in range, excluding `DRAFT` and `VOID`. | Invoice creation |
| Invoice paid balance | Sum of `amount_paid` on invoices created in range. This is an invoice cohort measure, not cash received in the same period. | Invoice creation and current balance |
| Receivables | Sum of `total - amount_paid` for invoices created in range that are `ISSUED` or `PARTIALLY_PAID`. | Invoice creation and current balance |
| Cash received | Sum of posted collection ledger entries whose `received_at` is in range. Refunded payment rows remain part of gross collections. | Payment receipt timestamp |
| Refunds | Sum of refund ledger entries whose `refunded_at` is in range. | Refund timestamp |
| Net cash received | Gross cash received less refunds in the selected period. | Payment and refund timestamps |

## Reconciliation

The reconciliation endpoint reports invoice-cohort totals separately from cash-period totals. For each invoice in the selected invoice-creation cohort, the expected paid balance is:

`posted collections - refunds`

A discrepancy is any invoice where its stored `amount_paid` differs from that ledger-derived net amount. The endpoint reports discrepancies; it does not silently repair them. Database deferred constraints also reject a transaction that would commit an inconsistent invoice/payment/refund balance.

## Interpretation cautions

- Metrics grouped by current state can change after the report period ends. They are not historical state-at-time snapshots.
- Queue wait is based on first `called_at`; returning a ticket to WAITING and calling again does not currently create a separate queue event interval.
- No-show rate excludes cancelled appointments from its denominator.
- Invoice paid balance and cash received have different date bases and must not be compared as if they were the same cohort.
- Currency is facility-configured; reports must not sum unlike currencies across facilities.
- Clinical acuity is clinician-assigned under an approved facility protocol. No acuity score or triage recommendation is computed by this software.
