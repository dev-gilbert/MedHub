# Phase 2 final hardening and release gates

**Working branch:** `phase-1/platform-foundation`  
**Environment:** synthetic-data UAT only until every release gate is signed.  
**Purpose:** close the remaining implementation, verification and external-approval work after the outpatient MVP.

This document is the authoritative closure plan for the outstanding items in `PHASE_2_OUTPATIENT_MVP_CHECKLIST.md`. A feature is not complete merely because its schema or endpoint exists. Completion requires implementation, automated tests, role-based UAT evidence and the applicable approval.

## 1. Scope and status model

Use these statuses in issues and evidence:

- **IMPLEMENTED**: code and schema exist.
- **AUTOMATED**: repeatable automated test exists and passes in CI.
- **UAT PASSED**: named role completed the scenario using synthetic data.
- **APPROVED**: authorized clinical, finance, privacy, security or regulatory reviewer signed the evidence.
- **BLOCKED**: external dependency or decision remains open.

Never mark an external approval as complete based on a developer test.

## 2. Patient identity and consent closure

### 2.1 Duplicate review and merge

Required workflow:

1. Registration/search may create a duplicate candidate, but must never merge automatically.
2. A reviewer opens a duplicate-review case with a reason and records the matching evidence categories. Do not persist unnecessary raw search terms or identity documents in audit metadata.
3. A reviewer records one of: NOT_DUPLICATE, CONFIRMED_DUPLICATE or ESCALATED.
4. A confirmed duplicate enters a separate merge-approval state. The reviewer who proposes the merge cannot approve it.
5. The approver must select the surviving patient, confirm both records are in the same tenant, and verify explicit facility access.
6. The merge executor rechecks both records under row lock, checks for active appointments/encounters/orders, and rejects unsafe merges.
7. Merge must be transactional and idempotent. Reparent all supported patient-linked records without changing clinical facts, authorship, timestamps, signed-note contents, payment ledger entries or invoice snapshots.
8. Retain the losing record as MERGED, point it to the survivor, preserve its MRN and identifiers as searchable aliases, and append immutable provenance: source, survivor, proposer, approver, executor, reason, timestamp and moved-record counts.
9. Never hard-delete a patient or overwrite a clinical record. Provide an auditable correction/reversal procedure; do not silently unmerge.
10. Search by the retired MRN/identifier must resolve to the surviving patient with an explicit merged-record indication and must not expose inaccessible facilities.

Acceptance: cross-tenant and cross-facility merge attempts fail closed; self-approval fails; a second execution cannot duplicate moves; signed notes and receipts remain byte-for-byte unchanged; all child-record counts reconcile before and after.

### 2.2 Guardian and proxy

Required workflow:

- Record relationship type, patient, representative identity/contact, authority basis, scope, effective dates, verification method, verifier and verification timestamp.
- Distinguish emergency contact from legal guardian and authorized proxy. Emergency-contact status alone grants no access.
- Scope permissions narrowly: appointment assistance, registration assistance, communication, record access or portal proxy. No implicit clinical decision-making authority.
- For minors or persons requiring a lawful representative, require the facility-approved authority basis and applicable local policy before enabling a protected scope.
- Support expiry, revocation, supersession and periodic re-verification.
- A representative may act only within the active scope and validity period.
- Every access or action performed by a proxy must record both the authenticated actor and the represented patient.
- Prevent a representative from approving their own authority where independent verification is required.

Acceptance: expired/revoked proxies cannot act; contact-only records cannot read charts; one patient's proxy cannot access another patient's data; all proxy actions are attributable to the human actor.

### 2.3 Consent

Required workflow:

- Capture consent type, purpose, status, scope, patient/representative, captured-by identity, capture method, timestamp, effective period, policy/form version and evidence reference.
- Record GRANTED, REFUSED, WITHDRAWN and EXPIRED as append-only events. A new decision supersedes the prior state; do not overwrite history.
- Verify representative authority and consent scope before accepting representative consent.
- Withdrawal takes effect prospectively and immediately blocks the affected optional processing/access. Do not delete historic care records or claim that withdrawal reverses lawful prior processing.
- Emergency-care exceptions, mandatory retention, minors and incapacity must follow facility policy and Rwanda legal review. The application must not invent legal exceptions.
- Do not make consent to optional communications, analytics or marketing a condition of receiving care.
- Display the current effective consent state and its history to authorized staff.

Acceptance: no silent overwrite; withdrawal is effective; evidence is attributable; expired consent is not treated as granted; cross-facility visibility follows explicit patient access and purpose.

## 3. Audited report export

Required workflow:

1. Export is a separate permission from viewing a report.
2. Require a bounded date range, facility scope, report type, purpose and requested format.
3. Re-run authorization and tenant/facility scoping at export time, not only when the report page was opened.
4. Use an allowlisted set of columns. Exclude clinical notes, free-text triage notes, identifiers and other sensitive fields unless the export is explicitly approved for that purpose.
5. Apply minimum-necessary aggregation or masking. Record the policy/version used.
6. Generate the file asynchronously for large exports. Store it in private encrypted object storage with short expiry and one-time/short-lived download authorization.
7. Never put patient data, file contents, tokens or signed URLs in application logs.
8. Record requester, tenant, facility, report type, filters, purpose, format, row count, generated time, expiry, SHA-256 checksum, policy version, download actor/time and outcome.
9. Deny cross-tenant/facility export, expired download, revoked access, unapproved columns and excessive date ranges.
10. Ensure export audit events cannot be edited or deleted by the exporting user.

Acceptance: checksum verifies the exact downloaded bytes; a repeat download is attributable; expired links fail; unauthorized exports fail without creating a file; export rows reconcile to the authorized source report.

## 4. Concurrent and failure-recovery verification

Run all race tests against PostgreSQL, not H2. Use independent database connections and barriers so requests overlap deterministically.

| Scenario | Required invariant |
|---|---|
| Two users book the same exclusive slot | Exactly one booking succeeds |
| Capacity-N slot receives N+1 simultaneous bookings | Exactly N active bookings succeed |
| Two requests allocate the same facility number | Numbers are unique and monotonic |
| Same payment idempotency key, same payload | One posted payment and one receipt |
| Same key, different payload | Conflict; no second ledger mutation |
| Two payments race for remaining invoice balance | Posted total never exceeds amount due |
| Refund requests race against one payment | Cumulative successful refunds never exceed posted amount |
| Refund retries use same idempotency key | One refund ledger entry |
| Invoice void races with payment | Exactly one valid terminal outcome; no payment on void invoice |
| Worker crashes after claiming an outbox item | Lease expiry permits safe retry; no duplicate side effect |
| Database disconnect occurs mid-transaction | Full rollback; retry behavior is deterministic |
| Client times out after commit | Idempotency key retrieves the committed result |

For each test assert database state, audit events, returned status and absence of orphan rows. Record test seed, run ID, concurrency level and commit SHA.

## 5. Exact financial reconciliation

Use integer minor units or exact `NUMERIC` arithmetic. Never use floating-point arithmetic for money.

For each invoice and currency:

- `gross_due = sum(issued invoice line quantity × immutable unit price)`
- `posted_net = sum(POSTED payment amounts) - sum(POSTED refund/reversal amounts)`
- `outstanding = gross_due - posted_net`
- `amount_paid = posted_net`
- `overpayment = max(posted_net - gross_due, 0)`

Do not combine different currencies. Do not compare invoice-cohort totals with cash-period totals without labeling the different time bases.

Finance UAT must reconcile:
1. Invoice-level opening balance, charges, posted payments, refunds/reversals and closing balance.
2. Payment-method totals by cash/bank/mobile-money/manual method.
3. Receipt sequence and missing/duplicate receipt checks.
4. Daily cash received by transaction timestamp and facility timezone.
5. Refunds separately from collections.
6. Voids and cancelled invoices separately from posted revenue.
7. Outstanding receivables by invoice cohort.
8. Ledger totals against a controlled source extract.

Any unexplained difference is a release blocker. Finance must sign the reconciliation workbook/report and the exact code SHA tested.

## 6. Clinical governance and terminology

The product team must not authoritatively decide clinical acuity thresholds or diagnosis terminology.

Before real care:
- Facility clinical governance lead supplies the approved triage protocol, version, acuity labels, escalation criteria, effective date and review date.
- A second authorized reviewer approves the protocol. The author cannot approve their own draft.
- Clinicians confirm the terminology catalogue and code-system versions (including local terminology mappings where applicable).
- Governance reviewers validate units, ranges, display labels, translations, escalation handoff, downtime workflow and documentation requirements.
- Test that the application records clinician-assigned acuity and does not autonomously diagnose, calculate acuity or recommend treatment.
- Record approval evidence, reviewer identity, role, date, protocol version and the facility scope.
- Retire superseded versions without rewriting historical observations.

## 7. Independent security, privacy and regulatory review

Provide the reviewer with:
- Threat model and data-flow diagrams.
- Tenant/facility isolation design and PostgreSQL RLS policies.
- Role/permission matrix and authorization tests.
- Authentication, MFA, session, token and account-recovery configuration.
- Encryption in transit/at rest, key custody and rotation procedure.
- Audit event catalogue, access review and retention configuration.
- Vulnerability/dependency/container scan results and remediation evidence.
- Backup encryption, restore evidence and disaster-recovery objectives.
- Incident response, breach escalation, support access and log-handling procedures.
- Data inventory, purpose/retention schedule, processor/hosting locations, subprocessors and cross-border transfer assessment.
- Applicable Rwanda health-data, privacy, records-retention, professional-practice and regulatory review from qualified local counsel/authorities.

Reviewer must be independent of the implementation and must record findings, severity, owner, due date, evidence and closure decision. No self-certification.

## 8. Production identity, secrets and operations

### Identity
- Dedicated production OIDC realm/issuer and clients; no local/test identity provider.
- Authorization Code + PKCE for browser clients; strict issuer and audience validation.
- MFA enforced for privileged roles; phishing-resistant MFA preferred where supported.
- Short-lived access tokens, controlled refresh rotation, session revocation and account deprovisioning.
- Separate break-glass access with approval, alerting, time limit and post-use review.
- No shared user accounts.

### Secrets
- Use a managed secret manager or orchestrator secret store.
- Generate unique high-entropy production secrets; do not reuse CI placeholders, local defaults or example encryption keys.
- Separate API, worker, migration and monitoring credentials.
- Least-privilege DB roles; migration credential unavailable to runtime workloads.
- Rotation, revocation and emergency replacement procedures tested.
- Secrets never committed to Git, frontend bundles, container layers or logs.

### Database and backups
- Managed PostgreSQL with TLS verification, private networking, encryption at rest and restricted ingress.
- Automated encrypted backups and point-in-time recovery.
- Define and approve RPO/RTO before go-live.
- Perform a restore to an isolated environment and verify row counts, constraints, migrations, tenant RLS, audit integrity and application startup.
- Backups must be protected from production administrator deletion where feasible.
- Document retention and secure expiry of backups.

### Monitoring and deployment
- Centralized structured logs with PHI minimization and correlation IDs.
- Metrics/alerts for API availability, latency, database saturation, failed logins, authorization denials, queue/outbox lag, dead letters, worker heartbeat, payment discrepancies and backup failures.
- Alert routing, on-call owner, escalation and runbooks tested.
- TLS at ingress, HSTS, secure cookies, restrictive CORS/CSP, request limits and security headers.
- Pin image versions/digests; scan images and dependencies; deploy immutable artifacts.
- Use backward-compatible migrations and documented rollback/forward-fix strategy.
- Staged deployment, smoke tests and explicit release approval.
- Do not expose Prometheus or management endpoints publicly.

## 9. Release decision

Production is **NO-GO** until all are true:

- [ ] All automated backend/frontend tests pass on the release SHA.
- [ ] PostgreSQL concurrency and failure-recovery suite passes.
- [ ] Synthetic end-to-end role UAT passes.
- [ ] Finance reconciliation is exact and signed.
- [ ] Clinical triage protocol and terminology are approved by facility governance.
- [ ] Independent security/privacy review has no open critical/high findings.
- [ ] Regulatory/legal/hosting/retention review is complete.
- [ ] Production identity/MFA and secret custody are verified.
- [ ] Backup restore and recovery drill pass against approved RPO/RTO.
- [ ] Monitoring, alerting, incident response and support access are operational.
- [ ] Duplicate merge, guardian/proxy, consent and report export controls pass their dedicated tests.
- [ ] Facility leadership signs the go-live decision.

A completed software build is not authorization to process real patient data.
