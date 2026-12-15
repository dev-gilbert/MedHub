# MedHub

**MedHub** is a Rwanda-first, web-based, multi-tenant Hospital Information Management System (HIMS) for hospitals, clinics, health centres and dispensaries.

The product is intended for commercial use by multiple independent healthcare organizations. It uses OpenClinic GA, including publicly visible Rwanda-specific work, as a functional reference. MedHub is an independent product with its own architecture, implementation, workflows and user experience.

> **Non-negotiable principle:** patient data integrity, confidentiality and availability are foundational product requirements, not optional enhancements.

## Product direction

- Web application for healthcare facilities of different sizes.
- Multi-organization SaaS with strict tenant isolation and facility/branch structures.
- Rwanda-first workflows, localization and integrations, designed for later regional expansion.
- Modular monolith initially, with explicit module boundaries and documented extraction paths.
- Clinician-controlled clinical decisions. No autonomous diagnosis, prescribing or treatment.
- Interoperability designed around established healthcare standards where applicable.

## Documentation

| Document | Purpose |
|---|---|
| [Product requirements](docs/PRODUCT_REQUIREMENTS.md) | Product goals, users, scope and acceptance criteria |
| [OpenClinic analysis](docs/OPENCLINIC_ANALYSIS.md) | Reference-system findings, evidence and product differentiation |
| [System architecture](docs/SYSTEM_ARCHITECTURE.md) | Application architecture, tenancy, runtime and technology choices |
| [Database ERD](docs/DATABASE_ERD.md) | Core domain model and relational design |
| [Module specifications](docs/MODULE_SPECIFICATIONS.md) | Functional behavior and module boundaries |
| [Security and compliance](docs/SECURITY_AND_COMPLIANCE.md) | Privacy, authorization, audit, resilience and governance |
| [API and integrations](docs/API_AND_INTEGRATIONS.md) | API conventions, interoperability and external systems |
| [UI/UX specification](docs/UI_UX_SPECIFICATION.md) | Navigation, design system and screen behavior |
| [Implementation roadmap](docs/IMPLEMENTATION_ROADMAP.md) | Phases, milestones, dependencies and definition of done |
| [Testing and deployment](docs/TESTING_AND_DEPLOYMENT.md) | Quality strategy, environments, release and operations |
| [Local development](docs/LOCAL_DEVELOPMENT.md) | Prerequisites, local services and quality commands |
| [Phase 1 checklist](docs/PHASE_1_PLATFORM_FOUNDATION_CHECKLIST.md) | Complete checked/unchecked Phase 1 scope and exit criteria |
| [Phase 2 outpatient MVP](docs/PHASE_2_OUTPATIENT_MVP.md) | Module contracts, workflows, ownership, state, security and exit gates |
| [Phase 2 checklist](docs/PHASE_2_OUTPATIENT_MVP_CHECKLIST.md) | Implementation status and remaining outpatient release gates |
| [Phase 2 UAT](docs/PHASE_2_OUTPATIENT_UAT.md) | Synthetic end-to-end test protocol, reconciliation and sign-off |
| [Phase 2 metric dictionary](docs/PHASE_2_METRIC_DICTIONARY.md) | Operational and financial metric definitions, date bases and interpretation |
| [Phase 1.10 identity and admin portal](docs/PHASE_1_10_IDENTITY_AND_ADMIN_PORTAL.md) | Keycloak, onboarding portal, SMTP delivery and deployment gates |
| [Tenant identity and RLS](docs/TENANCY_AND_IDENTITY.md) | OIDC identity mapping, membership checks and database isolation |
| [Contributing](CONTRIBUTING.md) | Branch, review and engineering requirements |

## Technology baseline

- Frontend: React + TypeScript + Vite
- Backend: Java 21 + Spring Boot
- Primary database: PostgreSQL
- Cache: Redis only where justified
- API: versioned REST; FHIR interoperability adapter
- Identity target: OpenID Connect/OAuth 2.0 with MFA
- Files: private S3-compatible object storage
- Runtime: Docker; orchestration chosen according to operational scale
- Observability: OpenTelemetry-compatible traces, metrics and structured logs

Validate dependency versions, hosting, residency, cost and operational capacity before production selection.

## Current implementation status

**Phase 1 platform foundation is in progress on branch `phase-1/platform-foundation`.** The branch now includes repository conventions, Spring Boot and React/TypeScript scaffolds, PostgreSQL migrations, separate local migration/runtime database roles, conditional OIDC JWT validation, active tenant-membership verification, request tenant context, transaction-local PostgreSQL RLS context, a health endpoint, integration tests and CI against PostgreSQL.

The backend has PostgreSQL integration coverage for organization onboarding, identity-scoped organization discovery, tenant-scoped row visibility, cross-tenant write rejection, facility-scoped RBAC, invitation security, facility lifecycle safeguards and active membership checks. The React portal supports multi-organization selection, owner and facility-administrator workspaces, branch/department/service-point lifecycle controls, invitations and scoped member administration. A local Keycloak realm defines TOTP enrollment for new users. A Prometheus metrics endpoint, structured logs, health probes and an optional private-network Prometheus scraper are included. This is still an engineering foundation, not a production-ready clinical system. Real browser Keycloak/TOTP smoke testing, production MFA enforcement, managed secrets, alerting/trace export, production infrastructure and independent security review remain release gates. Patient and clinical workflows are deliberately not part of Phase 1. CI results must be green for the latest branch head before merge.

## Development principles

1. Never sacrifice clinical safety or patient data integrity for delivery speed.
2. Every tenant-owned record must have an enforceable organization boundary.
3. Every sensitive action must be attributable, authorized and auditable.
4. Clinical records are corrected through traceable amendments, not silent overwrites.
5. External callbacks and payment events must be idempotent and reconcilable.
6. Prefer a coherent modular monolith over premature microservices.
7. Ship narrow, tested workflows before expanding module count.
8. Use synthetic data in development and testing. Never commit real patient information.

## Disclaimer

MedHub is software infrastructure, not a substitute for clinical judgment, facility governance, legal advice, medical-device assessment or regulatory approval. No live patient data should be processed until security, clinical safety, privacy, operational and regulatory readiness have been independently assessed.


## Organization onboarding and administration

Phase 1.9 adds a verified-OIDC organization onboarding API, first-facility provisioning, initial organization-owner and facility-administrator role templates, default General Services/Reception setup, and tenant-scoped facility/department/service-point administration. See [`docs/ORGANIZATION_ONBOARDING_AND_ADMINISTRATION.md`](docs/ORGANIZATION_ONBOARDING_AND_ADMINISTRATION.md). The browser onboarding and organization administration workspace is implemented in Phase 1.10 with Keycloak Authorization Code + PKCE.


## Phase 1.10 identity and administration portal

The React portal uses Keycloak Authorization Code + PKCE (S256). Local Keycloak is available through Docker Compose on port 8180. The portal supports organization registration, multi-organization switching, facility and department/service-point lifecycle management, organization overview, facility-scoped administrator invitations/revocation and organization-owner membership suspension/restoration. See the [Phase 1 platform foundation checklist](docs/PHASE_1_PLATFORM_FOUNDATION_CHECKLIST.md) for implementation and release status. SMTP delivery is implemented as a worker-only adapter but remains disabled by default. See [Phase 1.10 documentation](docs/PHASE_1_10_IDENTITY_AND_ADMIN_PORTAL.md).


## Phase 2 outpatient MVP (in progress)

Phase 2 is being implemented on the existing `phase-1/platform-foundation` branch. Migrations V21–V38 cover the outpatient schema, tenant-wide MPI with explicit facility access, resource scheduling/capacity, appointments and queues, triage observations and independently approved facility protocols, encounters, immutable signed notes and amendment chains, diagnoses, immutable service/tariff versions linked to orders and invoice lines, configurable prepaid/postpaid billing, reasoned encounter/invoice voiding, granular clinical transition permissions, manual payments, partial/full refunds, immutable receipts, follow-up and reconciliation/reporting.

The backend exposes the facility-scoped outpatient APIs and the React portal includes reception, queue, triage, encounter, catalog/order, billing, follow-up and report workspaces. Database constraints protect booking capacity, clinical note integrity, immutable tariff versions, invoice/line integrity, reasoned invoice voiding, payment/refund ledgers, receipt integrity and two-person triage protocol approval. Invoice price overrides retain the reason and responsible actor. Triage records only clinician-assigned acuity under an effective, approved facility protocol; MedHub does not calculate acuity or make clinical decisions. This remains an incremental implementation, not a completed outpatient product. The synthetic end-to-end UAT protocol is prepared but has not been executed or signed off. Full duplicate-review decisions/merge, guardian/consent workflows, independent clinical/security review, comprehensive PostgreSQL workflow/concurrency coverage, retention automation and production integration gates remain outstanding. No payment gateway is enabled before partner contract and sandbox access. See the [Phase 2 module contracts](docs/PHASE_2_OUTPATIENT_MVP.md), [Phase 2 checklist](docs/PHASE_2_OUTPATIENT_MVP_CHECKLIST.md) and [outpatient UAT protocol](docs/PHASE_2_OUTPATIENT_UAT.md). Use synthetic data only; do not process live patient data.
