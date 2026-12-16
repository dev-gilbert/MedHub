# Database ERD and domain model

This is a conceptual model, not a migration-ready schema. Validate with clinical, legal and facility stakeholders.

## Modeling rules
Use UUID primary keys; tenant_id on every tenant-owned row; facility_id where facility scope applies; composite tenant-aware foreign keys; UTC timestamptz; exact monetary representation (integer minor units plus currency or documented numeric precision); created/updated actor and timestamps; version columns; no silent destructive edits to signed records.

## Entity groups

### Platform
Tenant, Facility, Department, ServicePoint, UserAccount, TenantMembership, Role, Permission, RolePermission, MembershipRole, StaffProfile.

### Patient identity
Patient, PatientIdentifier, PatientContact, PatientAddress, PatientRelationship, PatientMergeEvent, PatientConsent.

### Care delivery
Appointment, QueueTicket, Encounter, ClinicalNote, ClinicalNoteVersion, Diagnosis, Observation, AllergyIntolerance, CarePlan, Referral.

### Orders and diagnostics
ServiceOrder, OrderItem, Specimen, LabResult, ImagingStudy, DiagnosticReport.

### Medication and stock
MedicationProduct, MedicationRequest, Dispense, MedicationAdministration, InventoryItem, StockLot, StockMovement, Supplier, PurchaseOrder.

### Finance
ChargeItem, Invoice, InvoiceLine, PaymentIntent, PaymentEvent, PaymentAllocation, Refund, Payer, InsuranceClaim, CreditNote.

### Governance and integration
AuditEvent, Document, IntegrationEndpoint, IntegrationMessage, OutboxEvent, DataAccessRequest, SecurityIncident.

## Relationship overview
- Tenant owns facilities, memberships and patients.
- Facility contains departments and service points.
- Patient has appointments, encounters, identifiers, consents and longitudinal records.
- Encounter has notes, diagnoses, observations and service orders.
- Orders may produce specimens, results, imaging studies and reports.
- Patient has medication requests and invoices.
- Invoice has lines, payment intents, allocations, refunds and claims.
- Integration endpoints own messages; domain transactions emit outbox events.

## Constraints and indexes
Unique tenant + medical record number; tenant + issuer + identifier hash; tenant + facility + invoice number; tenant + provider + provider event ID; tenant + idempotency key. Index patient search by normalized name, date of birth and keyed identifier hash. Index worklists by tenant, facility, status and relevant timestamp.

## Sensitive data
Encrypt/tokenize national identifiers and other highly sensitive values. For searchable identifiers, use keyed hashes with a rotation strategy, not unsalted hashes. Store file binaries in private object storage and metadata/checksum in the database. Keep keys outside the database.

## Corrections and retention
Patient merge is governed, audited and preserves source identifiers. Clinical corrections create linked versions with reason, author and time. Financial corrections use reversal/credit-note flows. Retention follows approved legal policy; do not invent universal deletion periods.

## Next steps
Translate this model into reviewed migrations, RLS policies, a data dictionary, terminology bindings, synthetic fixtures and automated constraint tests.


## Organization administration additions (Phase 1.9)

- `departments(tenant_id, facility_id, id)` belongs to one facility and has tenant/facility-scoped unique codes.
- `service_points(tenant_id, facility_id, department_id, id)` belongs to one department and uses a composite FK to prevent cross-facility/tenant attachment.
- `organizations` now stores optional registration/tax references and contact details.
- `facilities` now stores optional address, district, province and contact fields.
- Both `departments` and `service_points` use forced tenant RLS.
- `medhub_onboard_organization(...)` is a SECURITY DEFINER provisioning capability owned by the non-login `medhub_control_plane` role. It atomically provisions the organization, first facility, owner identity/membership/role, role templates, default department/service point and onboarding audit event.
