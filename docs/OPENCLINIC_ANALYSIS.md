# OpenClinic GA reference analysis

## Purpose
OpenClinic GA is a functional benchmark, not a product to clone. MedHub is an independent implementation with its own architecture, code, UX and product identity.

## Public evidence
The Rwanda Ministry of Health GitLab project is at https://repository.moh.gov.rw/emr/openclinic. Publicly indexed project metadata shows application areas including patient administration, medical records, ADT, laboratory, pharmacy, nursing, financial, HR, payroll, reporting, documents and APIs. Indexed activity includes ICD-11 integration alongside ICD-10 and ICPC-2, and RMS-related order lifecycle, product catalog and delivery-confirmation work.

OpenClinic GA public descriptions identify an integrated web-based hospital information system covering administration, clinical records, laboratory, radiology, pharmacy, finance and reporting. Public feature descriptions also reference standards and integrations such as HL7/FHIR, LOINC, SNOMED CT and DICOM/PACS.

## Rwanda lessons
A published 2026 retrospective study at CHUB describes OpenClinic GA use for registration, clinical documentation, laboratory, pharmacy and financial billing. It describes an asynchronous Mobile Money integration using Irembo Pay with MTN and Airtel paths, including payment initiation, gateway confirmation, background processing, status history and retries. The study is observational and does not establish that the payment channel alone caused every measured outcome.

The study distinguishes prepaid and postpaid services. MedHub must therefore support facility-configurable billing policies instead of enforcing payment-first universally.

## Benchmark-to-product response
| Benchmark domain | MedHub response |
|---|---|
| Patient administration and ADT | Strong MPI, duplicate review and governed merge |
| Clinical record | Longitudinal chart, signed-note versioning and provenance |
| ICD/clinical terminology | Versioned terminology service and mappings |
| Laboratory | Specimen chain of custody, verification and analyzer adapters |
| Radiology | Imaging workflow and PACS/DICOM boundary |
| Pharmacy | Medication safety, dispensing and lot/expiry traceability |
| Finance | Tariffs, prepaid/postpaid rules, claims and reconciliation |
| Reporting | Governed metrics with freshness and lineage |
| Integrations | Versioned adapters, retries, monitoring and dead-letter handling |
| Multi-facility operation | Tenant isolation, facility scope and configurable workflows |

## Opportunities
Modern task-oriented UX; robust tenant isolation; transparent audit; patient portal and consent; integration monitoring; offline-safe selected workflows; inventory forecasting; operational analytics; safe data export and tenant exit.

## Evidence limitations
This analysis uses public metadata, feature descriptions and published case-study evidence. It does not claim inspection of every source file, schema, authenticated workflow or live facility configuration. Verify the target release and workflows with actual users.

## Licensing
Public listings have shown inconsistent license labels across versions and sources. Before reusing any code, assets, schema or documentation, verify the exact revision, license file, dependency licenses and obligations. This blueprint assumes independent implementation; obtain legal review before reuse.

## Sources
- Rwanda MOH GitLab: https://repository.moh.gov.rw/emr/openclinic
- OpenClinic GA: https://sourceforge.net/projects/open-clinic/
- Rwanda CHUB study: https://formative.jmir.org/ (search the title “Asynchronous Mobile Money Integration for Bypassing the Cash Desk for Patient Payments…”)
