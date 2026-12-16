import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import PatientChart, { matchesEncounter } from './PatientChart';

describe('PatientChart', () => {
  it('renders clinical and financial tabs with patient identity context', () => {
    const call = (async <T,>() => ({} as T)) as <T,>(path: string, init?: RequestInit) => Promise<T>;
    const html = renderToStaticMarkup(createElement(PatientChart, {
      facilityId: '00000000-0000-0000-0000-000000000001',
      patient: { id: '00000000-0000-0000-0000-000000000002', medicalRecordNumber: 'MRN-001', givenName: 'Test', familyName: 'Patient' },
      call,
      onClose: vi.fn(),
    }));
    expect(html).toContain('Patient chart');
    expect(html).toContain('Clinical timeline');
    expect(html).toContain('Financial ledger');
    expect(html).toContain('MRN-001');
  });
});

describe('encounter record association', () => {
  const encounter = { id: 'enc-1', encounter_number: 'ENC-001' };
  it('matches records by immutable encounter id or encounter number', () => {
    expect(matchesEncounter({ encounter_id: 'enc-1' }, encounter)).toBe(true);
    expect(matchesEncounter({ encounter_number: 'ENC-001' }, encounter)).toBe(true);
    expect(matchesEncounter({ encounter_id: 'other', encounter_number: 'ENC-002' }, encounter)).toBe(false);
  });

  it('does not associate unlinked triage or financial records by patient alone', () => {
    expect(matchesEncounter({ patient_id: 'patient-1' }, encounter)).toBe(false);
    expect(matchesEncounter({ source_patient_id: 'patient-1' }, encounter)).toBe(false);
  });
});
