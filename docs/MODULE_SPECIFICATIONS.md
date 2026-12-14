# Module specifications

Every module must define ownership, scope, actors, permissions, state machine, validation, audit events, API, failure behavior, retention and acceptance tests.

## Platform and organization
Tenant lifecycle, facilities, departments, service points, configuration, numbering, localization, subscription entitlements and tenant export. Support access is time-bound, reasoned and audited.

## Identity and access
User invitation, MFA, SSO, role templates, facility membership, session revocation and access review. Authorization combines action, resource, tenant and facility scope. Deny by default.

## Patient administration / MPI
Search, registration, identifiers, demographics, guardian/proxy, consent, duplicate review and merge. Search before create; never auto-merge. Record merge reason, approver and provenance.

## Scheduling and queue
Provider/resource schedules, appointment, walk-in, check-in, queue, cancellation and no-show. Prevent double-booking according to resource policy. Clinical urgency rules require facility governance.

## OPD and clinical record
Encounter, history, observations, allergies, diagnoses, notes, plan, orders, referral and follow-up. Notes have draft, signed and amended states. Signed content is immutable; amendments link to prior versions.

## Emergency and triage
Arrival, observations, acuity, escalation and handoff. Triage scales and thresholds require clinical approval. Software must not independently make clinical decisions. Emergency access is justified and reviewed.

## Inpatient / ADT / nursing
Admission, transfer, bed occupancy, discharge, ward census, nursing notes, care plans, observations and medication administration. Enforce one active occupancy per bed and traceable transfer/discharge.

## Orders and laboratory
Service catalog, orders, collection, accession, specimen receipt, processing, analyzer interface, result review and verification. Preserve specimen chain of custody; reject/recollect with reason; final results require authorized verification.

## Imaging
Imaging request, scheduling, modality worklist, report and PACS references. DICOM binaries stay in PACS/object storage, not relational tables. Reports have draft/final/amended states.

## Medication and pharmacy
Catalog, prescription, pharmacist review, dispensing, substitution, returns, stock and administration. Substitution and partial dispensing require reason and traceability. Medication content and interaction alerts require qualified governance.

## Inventory and procurement
Catalog, suppliers, purchase requests/orders, receiving, lots, expiry, transfers, adjustments and stocktakes. Use a movement ledger; never overwrite stock balance without a movement record.

## Billing, claims and payments
Tariffs, charges, invoices, payer rules, preauthorization, claims, remittance, payment intents, refunds and reconciliation. Separate clinical order state from payment state. Support prepaid and postpaid service policies. Verify gateway events and deduplicate callbacks.

## Documents
Private upload, scanning, classification, preview, attachment, retention and legal hold. Malware scan, content validation, checksum, short-lived authorized download links and access audit.

## Reporting
Operational dashboards, queues, bed occupancy, lab turnaround, stock, revenue and receivables. Define every metric and enforce tenant/facility scope in queries and exports.

## Integrations
FHIR/HL7, payment gateways, RMS/suppliers, analyzers, PACS and national systems where authorized. Each integration needs contract version, sandbox, credential lifecycle, retries, idempotency, monitoring and reconciliation.

## Patient portal
Appointments, released results, invoices, receipts, profile correction requests, consent and secure messages. Proxy access is explicit and revocable. Show only approved information.

## Future modules
Maternity, theatre, blood bank, immunization, dental, dietetics, ambulance, telehealth and equipment maintenance require separate workflow and risk assessment.
