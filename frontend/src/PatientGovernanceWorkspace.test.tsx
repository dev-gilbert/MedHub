import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import PatientGovernanceWorkspace from './PatientGovernanceWorkspace';

describe('PatientGovernanceWorkspace',()=>{
 it('renders separate duplicate adjudication and merge approval worklists',()=>{
  const call=(async <T,>()=>[] as T) as <T,>(path:string,init?:RequestInit)=>Promise<T>;
  const html=renderToStaticMarkup(createElement(PatientGovernanceWorkspace,{
   facilityId:'00000000-0000-0000-0000-000000000001',call
  }));
  expect(html).toContain('Duplicate review worklist');
  expect(html).toContain('Independent merge governance');
  expect(html).toContain('A duplicate decision never merges records by itself');
 });
 it('renders representative and consent capture for a selected patient',()=>{
  const call=(async <T,>()=>[] as T) as <T,>(path:string,init?:RequestInit)=>Promise<T>;
  const html=renderToStaticMarkup(createElement(PatientGovernanceWorkspace,{
   facilityId:'00000000-0000-0000-0000-000000000001',
   patient:{id:'00000000-0000-0000-0000-000000000002',medicalRecordNumber:'MRN-1',givenName:'Synthetic',familyName:'Patient'},
   call
  }));
  expect(html).toContain('Record guardian / representative relationship');
  expect(html).toContain('Verify representative authority');
  expect(html).toContain('Consent history');
  expect(html).toContain('Record consent decision');
 });
});
