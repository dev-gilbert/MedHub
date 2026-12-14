# UI/UX specification

## Experience goals
A calm, fast clinical-grade interface that prioritizes readability, predictable navigation, low cognitive load and visible workflow status. Avoid decorative dashboards, excessive color and gradients.

## Application shell
Show organization/facility context, role-aware navigation, permission-aware patient search, user/session controls, notifications, breadcrumbs, unsaved-change indicator and connectivity state. Responsive for desktop/tablet, with focused mobile workflows.

## Navigation
Overview/My Work; Patients; Appointments/Queues; Clinical Care; Orders/Results; Laboratory; Imaging; Pharmacy; Inpatient/Wards; Billing/Payments; Inventory; Reports; Administration. Only show enabled and authorized modules.

## Role workspaces
Reception: lookup, registration, check-in and queue.
Nurse: triage, observations and handoff.
Clinician: chart, timeline, notes, diagnoses and orders.
Lab: collection, accessioning, processing and verification.
Pharmacist: prescription review, dispense and stock.
Cashier: charges, invoices, payment state and receipt.
Administrator: facility setup, access and operations.

## Patient chart
Persistent identity banner with verified identifiers, key alerts and encounter context. Timeline for encounters, diagnoses, allergies, medications, results, documents and admissions. Distinguish current, historical, entered-in-error and amended data. Mask sensitive identifiers by default.

## Clinical documentation
Autosave drafts with explicit sync state; show author, timestamp and status; preview before signing; confirm controlled signing action. Signed notes become read-only. Amendments require reason and link prior version. Show source/freshness for imported data.

## Forms and feedback
Progressive disclosure, grouped fields, inline validation and blocking-error summary. Preserve input after recoverable errors. Every asynchronous action shows pending/success/failure/attention. Prevent duplicate submissions. Pending payment is never displayed as paid; draft result is never displayed as verified.

## Accessibility and localization
Target WCAG 2.2 AA: keyboard access, visible focus, semantic labels, sufficient contrast, screen-reader announcements and scalable text. English initially; prepare Kinyarwanda and French. Store UTC timestamps and render facility-local time; use locale-aware date, number and currency formatting.

## Visual system
Restrained neutral palette, semantic colors for status/risk, clear typography, consistent tables/forms/dialogs and useful empty states. Avoid color-only meaning. Use charts only for defined operational questions.

## Safety patterns
Confirm patient identity before documentation, ordering or dispensing. Keep context visible. Prevent accidental patient switching with unsaved work. Distinguish draft/final states. Provide explicit cancel/correction/reversal flows. Emergency overrides require reason. AI-generated clinical text, if introduced, requires clinician review and attribution.

## Validation
Conduct moderated task tests with reception, nurses, clinicians, lab, pharmacy and cashier users. Measure completion, time, errors and backtracking. Test shared workstations, low bandwidth, power interruption and varied screen sizes using synthetic data.
