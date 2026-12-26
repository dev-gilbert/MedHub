import {createElement} from 'react';
import {renderToStaticMarkup} from 'react-dom/server';
import {describe,expect,it} from 'vitest';
import PharmacyWorkspace from './PharmacyWorkspace';
import LaboratoryWorkspace from './LaboratoryWorkspace';
const call=async <T,>():Promise<T>=>[] as T;
describe('Phase 3 workspaces',()=>{
 it('renders pharmacy workflow controls',()=>{
  const html=renderToStaticMarkup(createElement(PharmacyWorkspace,{facilityId:'facility',call}));
  for(const text of ['Medication catalog','Register lot','Stock movement','New prescription','Prescription review','Stock ledger']) expect(html).toContain(text);
 });
 it('renders laboratory worklist controls',()=>{
  const html=renderToStaticMarkup(createElement(LaboratoryWorkspace,{facilityId:'facility',call}));
  expect(html).toContain('Laboratory workspace');
  expect(html).toContain('Register case');
 });
});
