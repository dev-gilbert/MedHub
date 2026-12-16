# Phase 1.10: Keycloak identity and organization administration portal

## Delivered
- React browser client integrated with Keycloak using Authorization Code Flow with PKCE S256.
- Public SPA client; no browser client secret and no password/direct-access grant.
- Spring Security validates JWT signature, issuer and API audience.
- Local Keycloak realm import with the MedHub browser client, API audience mapper, TOTP policy and required TOTP enrollment action for new users.
- Organization registration wizard using verified OIDC identity.
- Organization overview, branch creation, department and service-point setup, administrator role lookup, facility-scoped invitation history/revocation, and member administration. Organization owners can suspend/restore memberships; facility administrators can only manage invitations and members within their assigned facility.
- Invitation acceptance handoff from email link to the authenticated API.
- SMTP invitation sender isolated to the worker profile.
- Container build files, ingress rate limits and production Compose template.

## Local setup
1. Copy frontend/.env.example to frontend/.env.local.
2. Start PostgreSQL and Keycloak: docker compose up -d postgres keycloak.
3. Open http://localhost:8180. Local admin credentials are development-only defaults; override them.
4. Start the API from backend with MEDHUB_OIDC_ISSUER_URI=http://localhost:8180/realms/medhub mvn spring-boot:run.
5. Start the frontend from frontend with npm install and npm run dev.
6. Create a development user in the Keycloak admin console and mark its email verified. Self-registration is disabled.
7. Sign in and register an organization. The verified Keycloak subject becomes the initial owner.

## Invitation email delivery
The SMTP adapter loads only in the worker profile and only when MEDHUB_INVITATION_SMTP_ENABLED=true. Activate delivery only in a dedicated worker after configuring:
- MEDHUB_INVITATION_DELIVERY_ENABLED=true
- MEDHUB_INVITATION_WORKER_SCHEDULER_ENABLED=true
- MEDHUB_INVITATION_SMTP_ENABLED=true
- SMTP_HOST, SMTP_PORT, SMTP_USERNAME, SMTP_PASSWORD
- SMTP_AUTH and SMTP_STARTTLS according to provider requirements
- MEDHUB_INVITATION_FROM as a verified sender
- MEDHUB_PUBLIC_BASE_URL as the externally reachable HTTPS frontend URL

SMTP secrets belong only in the worker secret store. Delivery remains at-least-once; SMTP cannot guarantee exactly-once email. The sender must never log raw invitation tokens or acceptance URLs.

## Production Keycloak requirements
The committed realm import is for local development only. It configures TOTP and makes TOTP enrollment a default required action for newly created users. Create a production realm with exact HTTPS redirect URIs and web origins, exact issuer URL, PKCE S256, medhub-api audience mapper, verified email, enforced MFA (OTP or WebAuthn), brute-force protection, strong password policy, disabled self-registration, separate administrators, persistent encrypted database and tested backup/restore. Replace localhost callback URLs. Do not use wildcard production redirects. Configure trusted proxy and hostname settings correctly.

## Ingress and deployment
compose.production.yml is a deployment template. It expects managed PostgreSQL with separately provisioned migration, API and worker roles. Do not use the local role bootstrap script or its example passwords in production.

infra/nginx/medhub.conf applies a 5 requests/minute onboarding limit, a 30 requests/second general API limit, a per-IP connection cap, a request-size limit and security headers. Terminate TLS at a trusted managed load balancer/ingress, restrict ingress network access, configure trusted proxy handling, and add WAF/bot controls. Do not trust arbitrary X-Forwarded-For values. Rate limiting is defense in depth, not an authorization mechanism.

## Security and go-live gates
- Verify wrong issuer, audience, expired and unsigned JWTs are rejected.
- Verify PKCE, state/nonce, logout and token refresh in supported browsers.
- Enforce MFA and verified email in the production realm.
- Verify tenant membership and PostgreSQL RLS prevent cross-tenant access.
- Verify facility administrators cannot access unrelated facilities.
- Verify self-suspension is blocked, revoked memberships cannot be reactivated through the admin endpoint, and the last active organization owner cannot be suspended.
- Verify onboarding abuse limits and ingress proxy trust.
- Verify invitation tokens are single-use, expiry-bound, never logged, and accepted only by the matching verified email.
- Verify SMTP credentials exist only in worker runtime and SMTP TLS is enforced.
- Run dependency, image, SAST/DAST and penetration tests; review database grants, RLS and SECURITY DEFINER functions.
- Test backups, PITR, key rotation, incident response and restore procedures.
- Obtain privacy, legal, clinical-safety and facility stakeholder sign-off.

This phase is implementation scaffolding, not independent security certification, clinical validation, regulatory approval or production readiness. Use synthetic data only until all gates are complete.


## Platform observability
The API management listener exposes readiness/liveness health and Prometheus metrics on TCP 9090, separate from public REST traffic. Production Compose keeps this listener on the private container network; Prometheus is an optional profile bound to host loopback. Structured Logstash JSON is emitted to stdout. Alert rules, log retention/forwarding, distributed trace export and incident ownership still require deployment setup. See `infra/observability/README.md`.
