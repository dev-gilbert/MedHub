// @vitest-environment jsdom
import { act, createElement } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, describe, expect, it, vi } from 'vitest';
import PatientGovernanceWorkspace from './PatientGovernanceWorkspace';

describe('patient governance interactions', () => {
  afterEach(() => { document.body.innerHTML = ''; });
  it('submits a refusal as a distinct consent event', async () => {
    Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
    const calls: {path:string; init?:RequestInit}[] = [];
    const call = vi.fn(async <T,>(path:string, init?:RequestInit):Promise<T> => {
      calls.push({path,init});
      return (init?.method === 'POST' ? {id:'synthetic-event'} : []) as T;
    });
    const host = document.createElement('div');
    document.body.appendChild(host);
    const root = createRoot(host);
    await act(async () => {
      root.render(createElement(PatientGovernanceWorkspace, {
        facilityId:'facility-1',
        patient:{id:'patient-1',medicalRecordNumber:'MRN-1',givenName:'Synthetic',familyName:'Patient'},
        call
      }));
    });
    const form = Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="consentType"]'));
    expect(form).toBeTruthy();
    const set = (name:string,value:string) => {
      const field=form!.querySelector<HTMLInputElement|HTMLSelectElement>('[name="'+name+'"]')!;
      field.value=value;
    };
    set('consentType','COMMUNICATION'); set('purposeCode','SMS_REMINDERS');
    set('status','REFUSED'); set('policyVersion','v1');
    await act(async () => { form!.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})); });
    const post=calls.find(c=>c.path.endsWith('/consents')&&c.init?.method==='POST');
    expect(post).toBeTruthy();
    expect(JSON.parse(String(post!.init!.body))).toMatchObject({status:'REFUSED',purposeCode:'SMS_REMINDERS'});
    await act(async () => { root.unmount(); });
  });
});
