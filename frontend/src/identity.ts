import Keycloak from 'keycloak-js';

const configured = Boolean(import.meta.env.VITE_OIDC_URL && import.meta.env.VITE_OIDC_REALM && import.meta.env.VITE_OIDC_CLIENT_ID);

export const identityConfigured = configured;
export const keycloak = configured
  ? new Keycloak({
      url: import.meta.env.VITE_OIDC_URL,
      realm: import.meta.env.VITE_OIDC_REALM,
      clientId: import.meta.env.VITE_OIDC_CLIENT_ID,
    })
  : null;

export async function initializeIdentity(): Promise<boolean> {
  if (!keycloak) return false;
  return keycloak.init({
    onLoad: 'check-sso',
    pkceMethod: 'S256',
    checkLoginIframe: false,
    silentCheckSsoRedirectUri: `${window.location.origin}/silent-check-sso.html`,
  });
}

export async function getAccessToken(): Promise<string> {
  if (!keycloak?.authenticated) throw new Error('Please sign in to continue.');
  await keycloak.updateToken(30);
  if (!keycloak.token) throw new Error('Your session has expired. Please sign in again.');
  return keycloak.token;
}
