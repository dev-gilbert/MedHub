# Organization onboarding and administration

Phase 1.9 introduces the first usable tenant setup path. It provisions an organization, its first facility, a default department and reception service point, and the authenticated user as the initial organization owner.

## Onboarding model

- The caller must already be authenticated by the configured OIDC resource server.
- The OIDC token must contain `email_verified: true`, a valid issuer, subject and email.
- The API accepts no organization ID, tenant ID, owner user ID, membership ID or role ID from the caller.
- The tenant membership filter is bypassed only for the exact `POST /api/v1/onboarding/organizations` route. Bearer-token authentication is still mandatory.
- The API calls `medhub_onboard_organization(...)`, a narrowly scoped SECURITY DEFINER database capability owned by the non-login `medhub_control_plane` role.
- The function creates the organization and first facility atomically, creates or resolves the authenticated OIDC user by exact issuer + subject, establishes the first active membership, seeds organization-owner and facility-administrator role templates, assigns the owner role, creates a default General Services department and Reception service point, and writes the onboarding audit event.
- A suspended/deprovisioned identity cannot be used to create an organization.
- The organization is created ACTIVE. The first owner is not an arbitrary email recipient; ownership is bound to the verified identity making the authenticated request.

The onboarding capability does not replace edge rate limiting, bot/abuse controls, production OIDC configuration or business-registration verification. Those must be applied before public production exposure.

## Register an organization

`POST /api/v1/onboarding/organizations`

Bearer token required. No `X-Tenant-ID` is required for this one route.

Example request:

```json
{
  "legalName": "Example Healthcare Ltd",
  "displayName": "Example Healthcare",
  "countryCode": "RW",
  "registrationNumber": "Optional registration reference",
  "taxIdentificationNumber": "Optional tax identifier",
  "contactEmail": "admin@example.rw",
  "contactPhone": "+250780000000",
  "facilityCode": "MAIN",
  "facilityName": "Example Main Clinic",
  "facilityType": "CLINIC",
  "facilityAddress": "Kigali",
  "facilityDistrict": "Gasabo",
  "facilityProvince": "Kigali City",
  "facilityPhone": "+250780000000",
  "facilityEmail": "clinic@example.rw"
}
```

Supported facility types: `HOSPITAL`, `CLINIC`, `HEALTH_CENTRE`, `DISPENSARY`, `OTHER`.

The response includes generated organization, facility, default department, default service point, owner membership and role-template IDs. Store the organization ID as the tenant selector for subsequent authenticated requests. The tenant selector is not a credential; every request still proves active membership and is constrained by PostgreSQL RLS.

## Organization and facility administration

All routes below require the normal authenticated tenant context, including `X-Tenant-ID`, active membership, database-backed permission checks and tenant RLS.

| Method | Endpoint | Permission |
|---|---|---|
| GET | `/api/v1/organization` | `organization.read` |
| GET | `/api/v1/organization/facilities` | `facility.read` for each returned facility |
| POST | `/api/v1/organization/facilities` | organization-scoped `facility.manage` |
| PATCH | `/api/v1/organization/facilities/{facilityId}/status` | `facility.manage` at the facility scope; organization must retain one active facility |
| GET | `/api/v1/organization/facilities/{facilityId}/departments` | `department.read` |
| POST | `/api/v1/organization/facilities/{facilityId}/departments` | `department.manage` |
| PATCH | `/api/v1/organization/facilities/{facilityId}/departments/{departmentId}/status` | `department.manage` |
| GET | `/api/v1/organization/facilities/{facilityId}/departments/{departmentId}/service-points` | `service_point.read` |
| POST | `/api/v1/organization/facilities/{facilityId}/departments/{departmentId}/service-points` | `service_point.manage` |
| PATCH | `/api/v1/organization/facilities/{facilityId}/departments/{departmentId}/service-points/{servicePointId}/status` | `service_point.manage` |
| GET | `/api/v1/organization/roles?facilityId={id}` | `role.read` at requested scope |
| GET | `/api/v1/organization/invitations?facilityId={id}` | `membership.read` at requested scope |
| GET | `/api/v1/organization/members?facilityId={id}` | `membership.read` at organization or facility scope, maximum 500 members |
| PATCH | `/api/v1/organization/members/{membershipId}/status` | organization-scoped `membership.manage` |
| POST | `/api/v1/organization/invitations` | `membership.invite` + `role.manage` at granted scope |
| DELETE | `/api/v1/organization/invitations/{invitationId}` | `membership.manage` at the invitation's organization/facility scope |

Facility codes and department/service-point codes are unique within their owning scope. Codes are normalized to uppercase. Facility, department and service-point status values are `ACTIVE` or `INACTIVE`. A facility cannot be deactivated if it is the organization's last active facility. Facility administrators can reactivate an inactive assigned facility, but an inactive facility cannot be used for department/service-point operations. Facility type, department type and service-point type are allow-listed by API validation and database constraints.

## Default roles

### ORGANIZATION_OWNER

Created for the first verified OIDC identity. Organization-scoped. Includes organization, facility, membership, role, audit, department and service-point administration permissions.

### FACILITY_ADMIN

Created as a facility-scoped role template. It can view the parent organization profile, administer the assigned facility, its departments and service points, list members in its assigned facility, and invite or revoke invitations only within that facility. Its `membership.manage` permission is facility-scoped and cannot suspend a tenant-wide membership. It does not receive organization-wide facility creation or organization-wide membership management.

The first owner is automatically made a member of the initial facility. When the owner creates additional facilities, active organization-wide role holders are automatically added as facility members so their organization-wide authority can operate at the new branch. Facility-scoped users are not automatically added to unrelated facilities.

Organization owners can list all organization members and suspend or restore eligible memberships. Facility administrators can list members attached to their assigned facility and manage only invitations within that facility; they cannot suspend a tenant-wide membership. The operation cannot target the acting user's own membership, cannot reactivate a revoked membership, and prevents suspending the final active organization owner. Every change is audited. Additional administrators are invited through the existing invitation lifecycle. The inviter must possess every permission included in the selected role at the target scope. The invitee cannot choose or alter the role, facility or tenant during acceptance. Verified OIDC email matching and one-time token acceptance remain mandatory.

## Data model

- `organizations`: legal/display name, country, registration/tax references, contact details and lifecycle status.
- `facilities`: branches with code, type, status and contact/location fields.
- `departments`: tenant- and facility-owned units.
- `service_points`: tenant-, facility- and department-owned work locations.
- `tenant_roles`, `tenant_role_permissions`, `membership_role_assignments`: scoped authorization.
- `tenant_memberships`, `facility_memberships`: organization and branch membership.
- `audit_events`: append-only administrative event history.

Departments and service points have forced row-level security, tenant-aware foreign keys and uniqueness constraints. A service point cannot be attached to a department in another facility or tenant.

## Operational and security boundaries

- No patient or clinical data is collected during organization onboarding.
- Do not trust a tenant ID, owner identity, role, facility ID or membership ID supplied in the request body.
- Do not treat an organization UUID as proof of access.
- Do not expose raw invitation tokens, token hashes or delivery ciphertext from administration endpoints.
- The onboarding function is atomic. A failure rolls back the organization, first facility, owner membership, roles, default department/service point and audit event together.
- The non-login function-owner role must remain narrowly privileged. Never grant it LOGIN or membership to the API/worker roles.
- Use HTTPS, verified OIDC issuer/audience, MFA, edge rate limits, bot/abuse controls and managed database secrets in production.
- The React browser portal now includes the Keycloak sign-in flow, authenticated organization discovery and workspace switching, organization onboarding wizard, organization overview, branch creation and lifecycle controls, department/service-point setup and lifecycle controls, administrator invitations, scoped invitation revocation and member access administration. The local Keycloak realm requires TOTP enrollment for newly created users. Production Keycloak configuration and a real browser end-to-end smoke test remain release gates.

## Verification checklist

- [x] Verified OIDC identity can create an organization (automated integration test).
- [x] Missing or false `email_verified` is rejected before provisioning (automated integration test).
- [ ] Suspended/deprovisioned identity is rejected by the database capability.
- [x] First facility, owner membership, owner role and default work locations are created atomically (automated integration test).
- [x] Owner can create another facility, department and service point (automated integration test).
- [x] Owner can invite a facility administrator through the existing encrypted outbox (automated integration test).
- [x] Facility-scoped permission evaluation denies access to unrelated facilities (automated authorization integration test).
- [x] Cross-tenant reads/writes are blocked by RLS and tenant-aware foreign keys (automated PostgreSQL integration test).
- [x] Onboarding and administrative changes use append-only audit events with minimized metadata; audit writes require authenticated tenant context.


Manual release checks not covered by these automated tests:
- [ ] Sign in through a freshly imported Keycloak realm in a real browser and complete TOTP enrollment.
- [ ] Verify the production Keycloak realm enforces MFA and verified email.
- [ ] Complete browser-based onboarding against a real configured Keycloak issuer.


Facility administrator authorization is scope-aware in both the API and portal. The role catalog is filtered to facility-scoped roles for a facility administrator; member lists and invitation history are restricted to the selected assigned facility. The UI hides organization-wide branch creation and tenant-wide membership suspension controls for facility-only administrators. The database migration backfills the facility role template and ensures future onboarding-created templates receive the same narrow permissions.


## Organization selection before tenant context

After OIDC sign-in, `GET /api/v1/identity/organizations` returns only active organizations for the exact JWT issuer + subject. It is the only authenticated API route that intentionally runs before a tenant is selected. A restricted SECURITY DEFINER function owned by `medhub_control_plane` returns only organization ID, display name and country; it does not expose member lists, patient data or cross-tenant records. The portal uses this list to select an existing workspace or register another organization. The route still requires a valid OIDC bearer token and does not accept a caller-supplied identity.
