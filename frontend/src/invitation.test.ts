import { describe, expect, it } from 'vitest';
import { captureInvitationFragment } from './invitation';

describe('invitation URL fragment handling', () => {
  it('extracts the invite token and removes it from the fragment', () => {
    expect(captureInvitationFragment('#invite=secret-token')).toEqual({
      token: 'secret-token',
      remainingHash: '',
    });
  });

  it('preserves unrelated fragment parameters', () => {
    expect(captureInvitationFragment('#tab=administrators&invite=secret-token')).toEqual({
      token: 'secret-token',
      remainingHash: '#tab=administrators',
    });
  });

  it('leaves fragments without an invitation unchanged', () => {
    expect(captureInvitationFragment('#tab=overview')).toEqual({
      token: null,
      remainingHash: '#tab=overview',
    });
  });
});
