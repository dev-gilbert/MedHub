# Phase 2: outpatient MVP and domain contracts

Status: outpatient workflow implementation is present on phase-1/platform-foundation. Migrations V21–V37, facility portal workflows, reporting, audit and financial controls are in place. Repository CI validates builds/migrations and targeted PostgreSQL governance/versioning tests. The MVP is not complete until full workflow/concurrency tests, end-to-end UAT, reconciliation, clinical governance, security and release gates pass.

## Product and safety boundary

The first end-to-end journey is patient search/registration → appointment or walk-in → queue → triage observations → encounter → notes/diagnoses → service order → invoice → payment/receipt → follow-up/report.

Clinical, administrative and financial states are independent. Payment failure never deletes or silently changes clinical work. Search before registration; duplicates require human review and are never auto-merged. Signed clinical content is immutable; correction creates a linked amendment with author, timestamp and reason. Triage protocols, acuity thresholds and alerts require facility clinical governance approval. Software records observations and escalation; it does not independently diagnose or make care decisions. Prepaid/postpaid is configurable by facility and service. Manual payment capture only until a partner contract, sandbox, callback specification, credentials, reconciliation and security approval exist.

## Mandatory contract for every module

- Ownership: one domain owns the source-of-truth record and lifecycle.
- Scope: tenant and facility are enforced in database constraints, RLS, backend authorization, jobs, cache, reports, exports and object storage.
- Actors and permissions: named human/service actors; backend checks action + resource + tenant + facility. UI visibility is not authorization. Deny by default.
- State machine: only explicit transitions; atomic and concurrency-safe.
- Validation: request and database validation; same-tenant/facility references; bounded inputs; idempotency for retryable creates.
- Audit: append-only actor-attributed event, reason for overrides, minimized metadata. Never log clinical payloads, credentials or payment secrets.
- API: versioned REST under /api/v1, UUID resource IDs and consistent 400/401/403/404/409/422 behavior.
- Failure: fail closed on missing identity, tenant, facility membership, permission, stale state or required persistence. No partial workflow commits.
- Retention: configurable approved facility/jurisdiction schedule, archive/export, legal hold, patient rights and secure disposal. Do not hardcode an invented universal duration.
- Acceptance: positive, negative, concurrency, cross-tenant, cross-facility, audit, rollback, retention/export and role-based UAT tests.

## Platform and organization
Owner: platform administration for tenant lifecycle/entitlements; tenant owner for organization; facility administrator for assigned facility. Actors: platform operator, organization owner, facility admin. Permissions: organization.read/manage, facility.read/manage, membership.manage, support.access. States: tenant PENDING → ACTIVE → SUSPENDED → CLOSED; facility ACTIVE ↔ INACTIVE; support grant REQUESTED → APPROVED → ACTIVE → EXPIRED/REVOKED. Validate entitlements at API/job boundaries, facility-scoped atomic numbering, timezone/locale/currency, and no orphaning active work. Audit lifecycle, configuration, export and support grant/use/revoke. APIs: existing organization/facility endpoints plus configuration, entitlements, support grants and tenant export. Failure: expired support grant returns 403; export fails closed. Retention: export manifests and support evidence under approved legal schedule. Tests: tenant isolation, inactive facility, entitlement denial, numbering race, support expiry and export checksum.

## Identity and access
Owner: identity domain owns OIDC user mapping, memberships, role assignments and session revocation. Actors: identity admin, owner, facility admin, user, IdP. Permissions: membership.invite/manage/read, role.manage/read, session.revoke, access.review. States: invitation PENDING → ACCEPTED/EXPIRED/REVOKED; membership INVITED → ACTIVE → SUSPENDED/REVOKED; assignment ACTIVE → REVOKED; session ACTIVE → REVOKED/EXPIRED. Validate exact issuer+subject, verified email, MFA policy, facility membership for facility roles and grantor permission ceiling. Audit invitations, role changes, session revocation and access review. APIs: existing invitation endpoints plus sessions, role assignments and access reviews. Failure: IdP outage blocks sensitive identity changes; no email-only identity fallback. Retention: identity/security audit per approved schedule. Tests: issuer mismatch, revoked session, cross-facility denial, expiry, MFA and privilege escalation.

## Patient administration / MPI
Owner: patient administration owns demographics and local identifiers. Actors: registration clerk, records officer, clinician, guardian/proxy. Permissions: patient.read/register, patient.identifier.manage, patient.duplicate.review, patient.merge. States: patient ACTIVE → INACTIVE/DECEASED; duplicate review OPEN → CONFIRMED_DUPLICATE/NOT_DUPLICATE/ESCALATED; merge is one-way with surviving and merged records. Validate search-before-create, normalized identifier uniqueness, demographics, guardian authority, consent and merge reason/distinct approver/provenance. Never auto-merge. Audit registration, identifier/consent/proxy changes, duplicate review and merge. APIs: facility patients/search, identifiers, relationships, consents, duplicate reviews and merge. Failure: identifier conflict 409; possible duplicates surfaced for review; merge rolls back fully and never deletes losing record. Retention: medical record and provenance per approved legal schedule. Tests: exact/partial search, duplicate candidate, no auto-merge, identifier collision, proxy expiry, cross-facility access, merge provenance and rollback.

## Scheduling and queue
Owner: scheduling owns resource availability, appointments and queue tickets. Actors: receptionist, scheduler, patient/proxy, provider, queue operator. Permissions: appointment.read/manage, queue.manage. States: appointment BOOKED → CONFIRMED → CHECKED_IN → IN_SERVICE → COMPLETED; CANCELLED/NO_SHOW terminal with reason. Queue WAITING → CALLED → IN_SERVICE → COMPLETED; CANCELLED/LEFT terminal. Validate resource-specific overlap policy, timezone, schedule windows, patient/facility/department/service-point alignment and cancellation reason. Audit booking, reschedule, cancellation, no-show, check-in, call, transfer and completion. APIs: schedules, availability, appointments, walk-ins and queues. Failure: slot race returns 409; queue failure leaves appointment unchanged; retries idempotent. Retention: operational history under approved schedule. Tests: concurrent slot booking, resource policy, walk-in, queue transitions, no-show and isolation.

## OPD and clinical record
Owner: clinical records owns encounters, notes, diagnoses, plans, orders, referral and follow-up. Actors: nurse, clinician, supervisor. Permissions: encounter.read/create/document/sign, order.read/create/cancel, followup.manage. States: encounter OPEN → IN_PROGRESS → COMPLETED/CANCELLED; note DRAFT → SIGNED → AMENDED via a new linked version; order REQUESTED → AUTHORIZED → SCHEDULED → IN_PROGRESS → COMPLETED/CANCELLED/REJECTED. Validate patient/encounter consistency, author, terminology system/version, required signing fields, immutable signed content and amendment reason/prior link. Audit encounter, note, diagnosis, order, referral and follow-up actions. APIs: encounters, notes, diagnoses, orders, referrals and follow-ups. Failure: stale sign request rejected; amendment never overwrites signed content; order failure does not alter encounter. Retention: clinical record and amendment history per approved schedule. Tests: signed immutability, amendment provenance, primary diagnosis uniqueness, state transitions and clinician UAT.

## Emergency and triage
Owner: clinical governance approves protocols; triage owns observations, escalation and handoff. Actors: triage nurse, emergency clinician, supervisor. Permissions: triage.record, encounter.create, time-bound emergency.access. States: arrival → observation → handoff → acknowledgement; corrections append a new observation. Validate units/ranges/source, approved protocol/version and documented emergency-access reason with retrospective review. No unapproved thresholds or autonomous decisions. Audit observation, correction, escalation, acknowledgement and emergency access. APIs: arrivals, observations, escalations, handoffs and emergency access. Failure: unavailable recipient leaves visible pending handoff, never silently drops it. Retention: clinical/safety-event schedule. Tests: boundary values, invalid units, handoff retry, protocol version, break-glass expiry and governance UAT.

## Orders and laboratory
Owner: laboratory owns specimen/accession/result lifecycle; ordering clinician owns request. Actors: clinician, collector, lab tech, verifier, analyzer. Permissions: lab.order/read/collect/process/verify. States: ORDERED → COLLECTION_PENDING → COLLECTED → RECEIVED → PROCESSING → RESULT_PENDING_REVIEW → VERIFIED; REJECTED/RECOLLECTED require reason. Validate specimen identity, barcode, collector/receiver, timestamps, transport, analyzer provenance and authorized final verifier. Audit chain-of-custody, rejection, result and verification. APIs: lab orders, specimens, accessions, results, analyzer adapters. Failure: analyzer outage queues safely; replay idempotent; chain gap blocks verification. Retention: clinical/accreditation schedule. Tests: chain of custody, reject/recollect, analyzer replay and verification.

## Imaging
Owner: imaging owns requests, schedule, reports and PACS references. DICOM binaries remain in PACS/object storage, never relational tables. Actors: clinician, scheduler, radiographer, radiologist. Permissions: imaging.order/schedule/report.finalize. States: REQUESTED → SCHEDULED → ACQUIRED → REPORT_DRAFT → FINAL; amendment is linked. Validate patient/order/accession/worklist and DICOM study references. Audit schedule, acquisition, finalization, amendment and PACS access. APIs: imaging requests, worklists, studies and reports. Failure: PACS outage leaves request pending. Retention: imaging/legal schedule. Tests: worklist match, PACS retry, immutable report and authorized retrieval.

## Medication and pharmacy
Owner: pharmacy owns catalog, pharmacist verification, dispensing, returns and stock movements. Actors: prescriber, pharmacist, dispenser, nurse. Permissions: medication.prescribe/review/dispense/return/administer. States: DRAFT → SIGNED → PHARMACY_REVIEW → PARTIALLY_DISPENSED/DISPENSED/CANCELLED. Validate approved catalog, dose/unit/form, allergy/interaction governance, substitution/partial reason, lot/expiry and prescriber authority. Audit prescribe, sign, review, substitution, dispense, return and administration. APIs: medication catalog, prescriptions, dispensing and returns. Failure: stock conflict blocks dispense; no silent substitution. Retention: pharmacy/clinical law. Tests: duplicate prescription, substitution reason, partial dispensing and expired lot.

## Inventory and procurement
Owner: inventory owns movement ledger and procurement per store/facility. Actors: storekeeper, purchaser, approver, receiver. Permissions: inventory.read/manage, procurement.request/approve/receive. States: request DRAFT → SUBMITTED → APPROVED/REJECTED → ORDERED → RECEIVED/CLOSED. Validate movement ledger as source of truth, no balance overwrite, lot/expiry, supplier, unit conversion and segregation of duties. Audit purchase, receipt, transfer, adjustment, stocktake and write-off. APIs: items, movements, lots, stocktakes and procurement. Failure: serialize concurrent stock issue; idempotent receiving; negative-stock policy explicit. Retention: statutory purchasing/tax schedule. Tests: ledger reconstruction, duplicate receipt, transfer, expired lot and reconciliation.

## Billing, claims and payments
Owner: revenue cycle owns tariffs, invoices, payer rules, payment ledger and reconciliation; clinical orders retain their own state. Actors: billing officer, cashier, payer, finance supervisor. Permissions: catalog.read/manage, billing.read/manage, billing.policy.manage, payment.collect/reverse. States: invoice DRAFT → ISSUED → PARTIALLY_PAID → PAID; VOID/REFUNDED controlled. Payment POSTED → REVERSED/REFUNDED with reason. Gateway intent/callback deferred until contract. Validate immutable price snapshots, decimal/currency, facility/service prepaid/postpaid policy, idempotency, amount not above balance, external reference uniqueness and reconciliation. Audit tariff/policy, charge, invoice, payment, reversal/refund and reconciliation. APIs: service catalog, billing policy, invoices, payments, receipts and reconciliation. Failure: duplicate payment returns prior result; overpayment/conflict 409; failed payment never deletes clinical work. Retention: accounting/tax schedule. Tests: prepaid/postpaid matrix, concurrent collection, idempotency, reversal, receipt totals and finance UAT.

## Documents, reporting, integrations and patient portal
- Documents owner: document service owns metadata/private object refs. Actors uploader/reviewer/records officer. Permissions document.upload/read/release/delete. State QUARANTINED → SCANNED → CLASSIFIED → RELEASED/REJECTED/HELD. Validate MIME/signature/size/checksum, malware scan, short-lived authorized link and access audit. API documents. Fail closed into quarantine. Retention includes legal hold. Tests malicious file, checksum, tenant leakage, expired link.
- Reporting owner: analytics owns metric definitions/read models. Actors facility manager, clinical/finance operations. Permission report.read. Define numerator, denominator, time window, timezone, exclusions, source and freshness for every metric. API reports; exports enforce same row scope and are audited. Fail closed on scope errors. Retention of extracts explicit. Tests reconcile dashboard totals to source ledgers.
- Integrations owner: integration platform owns connector contract/delivery state; domain system owns business record. Actors integration admin and partner service accounts. Permissions connector/facility scoped. Every connector needs contract/version, sandbox, credential rotation, retries, idempotency, monitoring and reconciliation. FHIR/HL7, RMS, suppliers, analyzers, PACS and national systems require authorization/data-sharing agreements. Payment gateway only after signed partner access. Tests signature, replay, duplicate, timeout and reconciliation.
- Patient portal owner: patient access owns projections, not clinical source records. Actors patient and explicit proxy. Permissions portal.appointment, portal.result.read, portal.invoice.read, portal.profile.request, portal.message. Proxy grants scoped, expiring, revocable. Only released results shown. Tests proxy expiry/revocation, unreleased-result denial and account recovery.

## Implementation slices and current status

1. 2.1 schema/invariants: patient/MPI, service catalog and policy, schedule, appointment, queue, triage, encounter, notes, diagnoses, orders, invoice, payment and follow-up; forced RLS, facility-aware FKs, state constraints and signed-note immutability. V21–V37 add tenant-wide MPI access, approved triage protocol governance, immutable tariff versions, invoice voiding, price-override provenance, reasoned encounter cancellation and action-specific clinical transition permissions. Targeted PostgreSQL governance and tariff-version tests are included.
2. 2.2 patient administration: facility-scoped search/registration, duplicate candidate response/review opening and UI are implemented. Duplicate decision/merge, guardian/proxy and consent lifecycle remain open.
3. 2.3 scheduling/queue: resource policy, availability, booking/rescheduling, walk-ins, check-in, queue state transitions and worklists are implemented. Concurrency/race tests remain open.
4. 2.4 triage/encounter: facility protocol draft/independent approval/retirement, observations, escalation/handoff, encounter lifecycle, signed/amended notes, diagnoses and follow-up are implemented. Clinical protocol content and real workflow approval remain external gates.
5. 2.5 service catalog, immutable tariff versions, order version snapshots and prepaid gate are implemented.
6. 2.6 service-level prepaid/postpaid policy, invoice create/issue/void, immutable line/tariff snapshots, manual payment, reversals/refunds, receipts and reconciliation are implemented. No gateway is enabled.
7. 2.7 tenant/facility-scoped reports, metric dictionary and audited read access are implemented. Synthetic UAT, reconciliation sign-off, security review and facility sign-off remain open.

## Exit gates

End-to-end UAT by reception, nursing, clinicians, cashier/finance and facility leadership; RLS and cross-facility negative tests for every resource/report; concurrency and rollback tests for appointments, numbering, merge and payments; signed-note immutability and audit review; billing reconciliation; clinical governance approval; privacy/security/hosting/legal/operations review; production identity, secrets, monitoring, incident response, backups and restore gates.

Until every gate is signed, Phase 2 is not production-ready and must use synthetic data only.


## Implemented outpatient API surface (current branch)

All routes below are facility-scoped under `/api/v1/facilities/{facilityId}/outpatient`. Every request also requires the verified OIDC identity, active tenant membership, active facility authorization and action-specific permission. The facility ID is not accepted as proof of tenant membership.

| Capability | Implemented routes |
|---|---|
| Catalog and billing policy | `GET/POST /catalog`, `PATCH /catalog/{serviceId}`, `GET/PUT /billing-policy` |
| Scheduling | `GET/POST /schedules`, `GET /availability?scheduleId=&date=` |
| Appointments | `GET/POST /appointments`, `PUT /appointments/{id}/reschedule`, `PATCH /appointments/{id}` |
| Walk-ins and queues | `POST /walk-ins`, `GET /queue/{servicePointId}`, `PATCH /queue/{ticketId}` |
| Triage protocols | `GET/POST /triage/protocols`, `POST /triage/protocols/{id}/approve`, `POST /triage/protocols/{id}/retire` |
| Triage observations | `GET/POST /triage`, `POST /triage/{observationId}/acknowledge` |
| Encounters and clinical notes | `GET/POST /encounters`, `PATCH /encounters/{id}`, `GET/POST /encounters/{id}/notes`, `POST /encounters/{id}/notes/{noteId}/sign` |
| Diagnoses and orders | `GET/POST /encounters/{id}/diagnoses`, `GET /orders`, `POST /encounters/{id}/orders`, `PATCH /orders/{orderId}` |
| Invoices and payments | `GET/POST /invoices`, `GET /invoices/{id}/lines`, `POST /invoices/{id}/issue`, `POST /invoices/{id}/void`, `GET/POST /invoices/{id}/payments`, `GET /payments/{paymentId}/receipt` |
| Reversals and refunds | `POST /payments/{paymentId}/reverse`, `GET/POST /payments/{paymentId}/refunds`, `GET /refunds/{refundId}/receipt` |
| Follow-up and reports | `GET/POST /follow-ups`, `PATCH /follow-ups/{taskId}`, `POST /follow-ups/mark-overdue`, `GET /reports/operational`, `GET /reconciliation` |

### Implemented workflow controls

- Schedule resources default to EXCLUSIVE booking. A facility can explicitly configure CAPACITY with a bounded maximum of 1–20 concurrent bookings. The database serializes facility booking checks and rejects resource-capacity conflicts. Availability returns timezone-aware, slot-aligned options.
- Rescheduling is limited to BOOKED/CONFIRMED appointments and requires a reason. Actor, timestamp and reason are retained.
- Appointment check-in and queue creation occur in one transaction. Queue cancellation/left transitions require reasons and synchronize linked appointment status.
- Triage protocols are facility-scoped and require a different clinical governance user to approve the author's draft. Approved protocol definitions are immutable; retirement requires a reason. Observations must reference an effective approved protocol and one of its acuity codes. Escalation requires a reason and assigned handoff recipient; only that recipient can acknowledge once. No automatic acuity score or treatment recommendation is generated.
- Encounters must reference an accessible patient, an active facility attending clinician and an in-service queue ticket when queue-linked. Completion requires a signed clinical note and synchronizes linked queue/appointment completion. Reasoned cancellation records actor/time and cancels linked active queue/appointment states atomically.
- Signed/amended notes are immutable. Amendments create a new version linked to the previous note with a required reason.
- Facility default billing policy is used when a new service catalog item is created without an explicit policy. Each service tariff version retains its own PREPAID/POSTPAID policy. Any PREPAID line makes an invoice PREPAID unless a permitted and authorized POSTPAID downgrade is explicitly selected. Orders and invoice lines retain the exact immutable tariff version used.
- Starting a linked order checks the invoice/payment gate. Payment failure does not mutate or delete the clinical order.
- Manual payments use idempotency keys, external-reference deduplication, an immutable payment ledger and immutable receipts. Partial/full refunds are separate immutable ledger entries with separate refund receipts. A payment with a partial refund cannot be reversed; refund the remaining balance instead. Invoice voiding is reasoned and attributed, and only unpaid DRAFT/ISSUED invoices may be voided. Price overrides persist reason and actor.
- Deferred database constraints reconcile invoice paid balance to collections less refunds and reconcile invoice totals to invoice lines. Issued invoices and lines, payment facts, receipts and refund facts are protected against mutation.
- Follow-up overdue state is advanced during worklist retrieval and through an explicit operational endpoint.
- Clinical and administrative writes emit actor-attributed audit events. Patient facility access is checked for clinical worklists and write paths. Sensitive clinical, triage, billing, receipt, reconciliation and report reads also emit minimized access audit events without recording clinical payloads.

### Permissions and ownership

| Domain | Owning actor | Principal permissions |
|---|---|---|
| Catalog, schedules, billing policy | Facility administrator / organization owner | `catalog.read`, `catalog.manage`, `schedule.manage`, `billing.policy.manage` |
| Reception, appointment, queue | Receptionist | `patient.read/register/duplicate.review`, `appointment.read/manage`, `queue.manage`, `schedule.manage` |
| Triage | Triage nurse | `patient.read`, `triage.read/record/escalate/handoff.acknowledge`, `triage.protocol.read` |
| Clinical care | Clinician | `encounter.*`, `order.*`, `triage.*`, `followup.manage`, `patient.read` |
| Triage protocol governance | Facility Clinical Governance Lead | `triage.protocol.read`, `triage.protocol.manage`, `triage.protocol.approve` (independent approver) |
| Triage and handoff | Triage nurse / assigned clinician | `triage.record`, `triage.read`, `triage.escalate`, `triage.handoff.acknowledge` |
| Encounter, notes, diagnoses, orders | Clinician | `encounter.read/create/document/sign/amend/start/close/cancel`, `order.read/create/authorize/schedule/start/complete/reject/cancel` |
| Invoices and payments | Cashier / billing officer | `billing.read/manage`, `payment.collect/reverse`, `invoice.reconcile` |
| Follow-up | Assigned clinician / authorized reception | `followup.manage` |
| Reports | Facility admin / billing officer | `report.read` |

The backend remains the authorization authority. Hiding a button or tab is not a security control.

### Current release limitations

- The API and facility portal workspace are implemented. Backend/frontend CI and targeted PostgreSQL tests pass on verified commits, but the latest branch-head changes must pass CI before release. End-to-end clinical/financial UAT has not been executed or signed off by a real facility.
- The UAT protocol is `docs/PHASE_2_OUTPATIENT_UAT.md`; all scenarios currently remain NOT RUN. Metric definitions are in `docs/PHASE_2_METRIC_DICTIONARY.md`.
- Clinical governance must approve triage protocol codes, acuity use, escalation and handoff procedures.
- No payment gateway is enabled. Gateway integration waits for a signed partner contract, sandbox access, callback signature specification, credentials, reconciliation and security approval.
- Patient duplicate candidate display exists; full duplicate-review decision, approver workflow and merge API remain outstanding.
- Retention durations, legal holds, archival/export automation and secure disposal are policy/design requirements, not yet production retention controls.
- Organization/facility custom role authoring, payer/insurance claims and national integrations are outside this outpatient release slice.
- The current frontend is an operational workspace, not a validated clinical user experience. Role-based usability, accessibility and real facility workflow review remain required.
- Do not use real patient data or claim production readiness until the UAT, reconciliation, security, clinical, privacy/legal and operations gates pass.
