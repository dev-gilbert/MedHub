# Local Keycloak realm

The local Compose stack imports `medhub` realm from `medhub-realm.json`.

- Browser client: `medhub-web`, public Authorization Code + PKCE (S256), no password grant.
- API audience: `medhub-api`, included in access tokens through a dedicated audience mapper.
- Email verification is enabled; invitation acceptance requires the verified email claim.
- Self-registration is disabled. Organization registration happens inside MedHub after authenticated sign-in.
- MFA: enable OTP/WebAuthn required actions and an organization-appropriate authentication flow before production. The development realm does not enforce a production MFA policy.

Local admin console: http://localhost:8180 (bootstrap admin credentials come from environment variables in the local Compose file). Do not reuse local credentials in shared environments.

For production, configure HTTPS hostname, strict redirect URI allow-list, trusted proxy headers, brute-force detection, password policy, MFA, email delivery, event retention and administrator separation. Never expose the Keycloak admin console publicly without a separate access control boundary.
