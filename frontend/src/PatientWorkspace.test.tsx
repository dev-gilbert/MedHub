import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import PatientWorkspace from './PatientWorkspace';

describe('PatientWorkspace', () => {
  it('renders patient search and registration controls', () => {
    const call = (async <T,>() => [] as T) as <T,>(path: string, init?: RequestInit) => Promise<T>;
    const html = renderToStaticMarkup(createElement(PatientWorkspace, {
      facilityId: '00000000-0000-0000-0000-000000000001',
      call,
    }));
    expect(html).toContain('Find a patient');
    expect(html).toContain('Register a patient');
    expect(html).toContain('Search records');
    expect(html).toContain('Given name');
    expect(html).toContain('Family name');
    expect(html).toContain('Search by medical record number');
  });
});
