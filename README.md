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

## Proposed technology baseline

- Frontend: React + TypeScript
- Backend: Java + Spring Boot
- Primary database: PostgreSQL
- Cache and short-lived coordination: Redis, only where justified
- API: versioned REST; FHIR interoperability adapter
- Identity: OpenID Connect/OAuth 2.0 with MFA
- Files: private S3-compatible object storage
- Runtime: Docker containers; managed orchestration chosen according to operational scale
- Observability: OpenTelemetry-compatible traces, metrics and structured logs

These are architecture decisions for the initial blueprint. Validate versions, hosting, residency, cost and operational capacity before production selection.

## Status

**Phase: product discovery and architecture baseline.** This repository currently contains planning documentation, not a production-ready clinical system. Clinical workflows, local regulatory requirements, terminology licensing, hosting/residency and facility operating procedures must be validated with qualified stakeholders before go-live.

## Development principles

1. Never sacrifice clinical safety or patient data integrity for delivery speed.
2. Every tenant-owned record must have an enforceable organization boundary.
3. Every sensitive action must be attributable, authorized and auditable.
4. Clinical records are corrected through traceable amendments, not silent overwrites.
5. External callbacks and payment events must be idempotent and reconcilable.
6. Prefer a coherent modular monolith over premature microservices.
7. Ship narrow, tested workflows before expanding module count.
8. Use synthetic data in development and testing. Never commit real patient information.

## First implementation milestone

Establish repository conventions, backend/frontend scaffolding, identity and tenant foundations, facility configuration, audit infrastructure, patient identity and registration, and a thin outpatient encounter workflow. See [Implementation roadmap](docs/IMPLEMENTATION_ROADMAP.md).

## Disclaimer

MedHub is software infrastructure, not a substitute for clinical judgment, facility governance, legal advice, medical-device assessment or regulatory approval. No live patient data should be processed until security, clinical safety, privacy, operational and regulatory readiness have been independently assessed.
