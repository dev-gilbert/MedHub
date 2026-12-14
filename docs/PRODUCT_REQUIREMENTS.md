# Product requirements

## Vision
MedHub is a Rwanda-first commercial web HIMS for hospitals, clinics, health centres and dispensaries. It supports multiple independent healthcare organizations with strong patient data integrity, confidentiality and availability.

## Outcomes
- Consistent patient identity across visits and facilities.
- Safe, traceable clinical and operational workflows.
- Reliable order, specimen, result, prescription, dispensing, invoice and payment lifecycles.
- Facility-level workflow configuration and role-based work queues.
- Governed reports and interoperable APIs.

## Users
Reception, triage nurses, clinicians, ward nurses, laboratory staff, radiology staff, pharmacists, cashiers, claims officers, facility administrators, organization owners, auditors and patients/caregivers.

## Scope
Platform: tenants, facilities, departments, service points, users, roles, permissions, configuration and audit.
Clinical: MPI, appointments, queues, OPD, encounters, notes, diagnoses, allergies, observations, care plans, orders, referrals and follow-up.
Operations: ADT, wards, beds, nursing, laboratory, imaging, pharmacy, inventory, procurement, billing, payments, insurance, HR and reporting.
Patient engagement: portal, approved results, appointments, receipts, consent and proxy access.
Future specialties: maternity, theatre, blood bank, immunization, dental, dietetics, ambulance and telehealth.

## MVP
Deliver one complete outpatient journey: tenant setup, user access, patient search/registration, appointment or walk-in, triage, clinician encounter, diagnosis and order, invoice, payment or configured postpaid handling, receipt, follow-up and audit/reporting.

## Non-functional baseline
- Deny-by-default authorization and MFA for privileged users.
- Tenant isolation enforced in application and database.
- Append-only audit for sensitive actions and clinical provenance.
- Transactional integrity, versioned notes and idempotent integrations.
- Encrypted transport, storage and backups.
- Restore-tested backups and documented disaster recovery.
- Accessible, responsive UI; WCAG 2.2 AA target.
- English first, with Kinyarwanda and French localization capability.
- Provisional performance target: p95 under 2 seconds for common reads under agreed load.

## Critical requirements
1. Search before patient creation; suspected duplicates require human review.
2. Signed notes and verified results cannot be silently overwritten.
3. Corrections create linked amendments with author, timestamp and reason.
4. Clinical order state is separate from payment state.
5. Payment callbacks are authenticated, deduplicated and idempotent.
6. Facilities configure prepaid and postpaid service policies.
7. Every state transition is authorized and auditable.
8. Cross-tenant access is impossible through APIs, reports, files, search or jobs.

## Acceptance and launch gates
Complete end-to-end UAT; pass tenant isolation and security tests; reconcile invoices/payments; demonstrate backup restoration; validate workflows with qualified facility users; complete privacy, regulatory and clinical safety reviews; establish training, support and downtime procedures.

## Out of scope
No autonomous diagnosis, prescribing or treatment. AI-assisted content, if ever introduced, requires clinician review and explicit attribution. No live patient data before legal, security, privacy, clinical and operational readiness.
