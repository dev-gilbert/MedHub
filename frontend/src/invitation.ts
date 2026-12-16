export type CapturedInvitationFragment = {
  token: string | null;
  remainingHash: string;
};

/**
 * Invitation secrets arrive in the URL fragment so browsers do not send them
 * in HTTP requests or Referer headers. Remove the secret before OIDC login.
 */
export function captureInvitationFragment(hash: string): CapturedInvitationFragment {
  const fragment = new URLSearchParams(hash.startsWith('#') ? hash.slice(1) : hash);
  const token = fragment.get('invite');
  if (!token) return { token: null, remainingHash: hash };

  fragment.delete('invite');
  const remaining = fragment.toString();
  return { token, remainingHash: remaining ? `#${remaining}` : '' };
}
