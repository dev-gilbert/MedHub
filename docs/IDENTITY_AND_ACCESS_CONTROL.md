# Identity, organization and access control

## Status

Phase 1.2 design and database foundation. This document describes the intended security contract. It is not evidence that a production identity provider, MFA, invitation delivery or administrator UI is configured.

## Identity boundary

- The identity provider authenticates people using OIDC.
- MedHub validates token signature, issuer, audience, expiry and required claims.
- A MedHub user is mapped by the exact pair `(identity_issuer, identity_subject)`; email is not an identity key.
- Email is a contact and invitation-matching attribute. It must be verified by the identity provider before invitation acceptance.
- No public self-registration. A user joins an organization only through an approved, unexpired invitation or a controlled platform onboarding process.
- MFA is an identity-provider policy. Require phishing-resistant MFA for platform operators and privileged organization administrators where supported. MedHub must not claim MFA is active until the IdP policy is configured and verified.

## Scope hierarchy

```text
Platform operations (separate trust domain)
  └── Organization / tenant
        ├── Organization-wide roles
        └── Facility
              └── Facility-scoped roles
                    └── Department/service-point scope (future extension)
```

An organization is the tenant boundary. A person may hold memberships in multiple organizations. Facility access is explicit through `facility_memberships`. A facility-scoped role assignment is valid only when the membership is also linked to that facility.

Department and service-point authorization will be added when those resource tables and workflows are introduced. Do not simulate department-level access with free-form strings.

## Authorization data model

- `permission_catalog`: global, code-defined permission vocabulary. Permission keys are stable API/security identifiers.
- `tenant_roles`: tenant-owned role definitions with either `ORGANIZATION` or `FACILITY` scope.
- `tenant_role_permissions`: permissions granted by a role.
- `membership_role_assignments`: a membership's role at organization scope or at one explicit facility. Revocation is timestamped, not deleted.
- `facility_memberships`: explicit facility membership prerequisite.
- `tenant_invitations`: one-time invitation lifecycle. Only a SHA-256 token hash is stored.

Suggested role templates are seeded per tenant during trusted onboarding, then copied into tenant-owned role rows. Initial templates should include Organization Owner, Organization Administrator, Facility Administrator, Clinician, Nurse, Receptionist, Cashier, Laboratory Technician, Pharmacist, Inventory Officer, Auditor and Read-only Reporting. Templates are starting points, not universal clinical policy. Each facility must review least-privilege assignments.

## Permission evaluation

Every protected use case must require all of the following:

1. A valid authenticated principal.
2. An active MedHub user.
3. An active membership in the selected tenant.
4. An active role assignment for the requested scope.
5. An active role with the required permission.
6. For facility resources, explicit facility membership and a role assignment scoped to that facility, or an explicitly authorized organization-wide permission.
7. Database tenant context and RLS for tenant-owned data access.

Authorization is deny-by-default. Missing tenant, facility, role, permission, or context means deny. Never trust a client-supplied role, permission list, tenant ID, facility ID or department ID. The tenant header is only a selector; it is checked against the authenticated user's membership.

Do not treat UI navigation visibility as authorization. Enforce authorization in the backend service/use-case layer and, where appropriate, at the HTTP boundary. Queries and mutations must also be tenant- and facility-scoped.

## Invitation lifecycle

1. An authorized inviter submits an email and optional facility scope.
2. The API normalizes the email, verifies inviter permission and creates a cryptographically random, single-use token.
3. Persist only the SHA-256 token hash, tenant, inviter, expiry and pending status. Never log the raw token.
4. Deliver the raw token through a configured email/SMS delivery adapter. If delivery fails, mark/revoke the invitation and permit a new invitation.
5. Acceptance requires a valid token, pending status, unexpired invitation, verified matching email from the OIDC identity and an active tenant.
6. In one transaction, create or resolve the external identity mapping, create the tenant membership, attach permitted facility memberships and role assignments, and mark the invitation accepted.
7. Expiry and revocation are terminal. Acceptance is idempotent and concurrent acceptance must not create duplicate memberships.

Invitation tokens should have at least 256 bits of entropy, be URL-safe, expire within a short configurable period (default 72 hours), and be invalidated after one successful acceptance. Rate-limit creation and acceptance attempts. Do not disclose whether an email already belongs to an account.

## Organization onboarding and privileged operations

The runtime API role must not receive `BYPASSRLS`, table ownership or broad cross-tenant access. Tenant bootstrap is a separate, narrowly controlled control-plane operation. It must create the organization, first facility, owner identity/membership, owner role and initial role assignment atomically. The bootstrap path must be explicitly audited and must not become a general-purpose RLS bypass.

Platform support access is separate from clinical organization roles. Support access must be time-bound, reasoned, least-privilege and audited. Support operators do not automatically receive patient-record access.

## Audit requirements

Record actor, tenant, facility, action, resource type/id, outcome, reason code, correlation ID and timestamp. Avoid copying patient or clinical payloads into metadata. Audit security-sensitive reads, exports, invitation lifecycle, role changes, membership changes, tenant bootstrap and break-glass events. Audit events are append-only; clinical note/result version history is a separate domain concern.

The V4 database migration installs an UPDATE/DELETE rejection trigger on `audit_events` and revokes UPDATE, DELETE and TRUNCATE from the runtime role. The runtime role retains SELECT and INSERT, subject to RLS. This is database-level protection, not yet an application audit-event service.

## Required tests before enabling endpoints

- A user in tenant A cannot read or mutate tenant B roles, assignments, invitations or facilities.
- A facility-scoped role cannot authorize another facility.
- A facility-scoped assignment without facility membership is rejected by the database.
- An organization-scoped role cannot be silently narrowed or widened by a request parameter.
- Revoked/inactive roles and memberships grant no permissions.
- Unknown permission keys and missing tenant context deny access.
- A pending invitation cannot be reused, accepted after expiry, accepted with an unverified/mismatched email, or accepted twice.
- Token hashes, not raw invitation tokens, are persisted.
- The runtime database role cannot update/delete/truncate audit events or bypass RLS.
- Every protected API path has negative authorization tests.

## Current implementation boundary

The V3 migration introduces the permission catalog, tenant-owned roles, role permissions, scoped role assignments, invitation persistence and database validation for role scope. The V4 migration enforces append-only audit events at the database layer. The V5 migration makes the global permission catalog read-only to the runtime role. The backend now includes a database-backed `MedHubAuthorization` permission evaluator and Spring method-security support. Protected endpoints must use explicit `@PreAuthorize` checks or equivalent use-case authorization; no organization-administration endpoints are exposed yet. OIDC invitation acceptance, email delivery, trusted tenant bootstrap, application audit service, administrator UI and verified IdP MFA policy remain outstanding. Do not enable protected organization-administration endpoints until authorization and control-plane tests are in place.
