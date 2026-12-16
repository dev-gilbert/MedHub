# API and integrations

## API conventions
Version REST under /api/v1. Maintain OpenAPI contracts. Use JSON over HTTPS, OIDC/OAuth 2.0, server-side authorization, UUID resource identifiers, pagination, allowlisted filters, stable error envelopes, idempotency keys for retryable commands and ETags/version fields for optimistic concurrency. Derive tenant from authenticated membership, not an arbitrary caller field.

Resource families: organizations, facilities, departments, users, patients, appointments, queues, encounters, notes, diagnoses, observations, orders, specimens, results, medication requests, dispenses, invoices, payments, claims, documents, reports and audit events.

## Error model
Return machine-readable code, safe message, correlation ID and optional field errors. Do not disclose stack traces, SQL, secrets or whether another tenant's resource exists. Use appropriate 4xx/5xx status semantics.

## FHIR
Use HL7 FHIR as an interoperability boundary, not necessarily the internal database model. Candidate resources: Patient, RelatedPerson, Practitioner, Organization, Location, Encounter, Appointment, Condition, Observation, AllergyIntolerance, ServiceRequest, Specimen, DiagnosticReport, ImagingStudy, MedicationRequest, MedicationDispense, MedicationAdministration, CarePlan and DocumentReference. Select a supported release and national implementation guide after stakeholder confirmation. Publish CapabilityStatement, profiles, terminology bindings and conformance tests.

## HL7 v2 and devices
Adapters may support analyzer and legacy-system messages. Define message profiles, acknowledgement behavior, transport security, patient/order matching, duplicate handling and error queues. Malformed or uncorrelated messages must never silently alter verified results.

## Terminology
Manage code system, version, code, display, language, status, mapping and provenance. Candidate standards include ICD-10/11, ICPC-2, SNOMED CT, LOINC and medication terminologies such as RxNorm where licensed and appropriate. Confirm licensing and national policy before distribution.

## Payment integration sequence
1. Create invoice and payment intent transactionally.
2. Initiate provider request with unique idempotency key.
3. Persist provider reference and pending state.
4. Receive authenticated webhook or poll provider.
5. Verify signature, timestamp/replay protection and reference.
6. Deduplicate provider event and transition state transactionally.
7. Allocate confirmed funds exactly once.
8. Publish outbox event and update work queues.
9. Reconcile provider settlement reports.
10. Route ambiguous cases to an authorized exception workbench.

A browser redirect is not proof of payment. Payment state remains separate from clinical order state. Facility policy determines prepaid/postpaid services.

## RMS and supply integration
Model catalog mapping, order request, acceptance, fulfillment, delivery confirmation, returns and reconciliation. External identifiers include issuer/system. Retries cannot duplicate orders or stock receipts. Obtain actual partner API contracts before implementation.

## Integration platform
Per-tenant endpoints, secret references, sandbox/production separation, versioned mapping, retries with backoff/jitter, dead-letter queue, operator replay with idempotency, message tracing, payload hashes, redacted diagnostics, timeouts, circuit breakers, health checks and credential rotation.

## Webhook security
Use signed payloads, TLS, replay protection, timestamp tolerance, secret rotation and event deduplication. Validate payload size/schema. Acknowledge after durable receipt; process asynchronously where appropriate. Never log raw sensitive payloads or secrets.

## Governance
Every API/integration has an owner, contract version, scopes, rate limits, data classification, deprecation schedule, support contact and compatibility tests.


## Organization onboarding and administration (Phase 1.9)

The authenticated `POST /api/v1/onboarding/organizations` route provisions an organization and its first facility for an OIDC identity whose `email_verified` claim is literally `true`. This single route is exempted from tenant membership selection; bearer-token authentication remains mandatory. Subsequent administration routes require the normal `X-Tenant-ID`, active membership, authorization and RLS path. Endpoints cover organization profile, facilities, departments, service points, role templates and administrator invitations. Full request contracts and permissions are documented in [`ORGANIZATION_ONBOARDING_AND_ADMINISTRATION.md`](ORGANIZATION_ONBOARDING_AND_ADMINISTRATION.md).
