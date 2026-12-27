// @vitest-environment jsdom
import { act, createElement } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, describe, expect, it } from 'vitest';
import PatientGovernanceWorkspace from './PatientGovernanceWorkspace';

describe('patient governance interactions', () => {
  afterEach(() => { document.body.innerHTML = ''; });
  it('submits a refusal as a distinct consent event', async () => {
    Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
    const calls: {path:string; init?:RequestInit}[] = [];
    const call = async <T,>(path:string, init?:RequestInit):Promise<T> => {
      calls.push({path,init});
      return (init?.method === 'POST' ? {id:'synthetic-event'} : []) as T;
    };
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
  it('requires a reason before approving and confirms before executing a merge', async () => {
    Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
    const calls: {path:string; init?:RequestInit}[] = [];
    const call = async <T,>(path:string, init?:RequestInit):Promise<T> => {
      calls.push({path,init});
      if (path.endsWith('/merge-requests') && !init?.method)
        return [{id:'pending',status:'PENDING_APPROVAL'},{id:'approved',status:'APPROVED'}] as T;
      return (init?.method === 'POST' ? {id:'ok'} : []) as T;
    };
    const host=document.createElement('div');
    document.body.appendChild(host);
    const root=createRoot(host);
    await act(async()=>{root.render(createElement(PatientGovernanceWorkspace,{facilityId:'facility-1',call}));});
    const button=(label:string)=>Array.from(host.querySelectorAll('button')).find(b=>b.textContent===label)!;
    expect(button('Approve').disabled).toBe(true);
    expect(button('Reject').disabled).toBe(true);
    const reason=Array.from(host.querySelectorAll('textarea')).find(t=>t.closest('label')?.textContent?.includes('Approval / rejection reason'))!;
    await act(async()=>{
      const setter=Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value')!.set!;
      setter.call(reason,'Independent review completed');
      reason.dispatchEvent(new Event('input',{bubbles:true}));
      reason.dispatchEvent(new Event('change',{bubbles:true}));
    });
    expect(button('Approve').disabled).toBe(false);
    await act(async()=>{button('Approve').click();});
    expect(calls.some(c=>c.path.endsWith('/pending/approve')&&c.init?.method==='POST')).toBe(true);
    const original=window.confirm;
    try {
      window.confirm=()=>false;
      await act(async()=>{button('Execute approved merge').click();});
      expect(calls.some(c=>c.path.endsWith('/approved/execute'))).toBe(false);
      window.confirm=()=>true;
      await act(async()=>{button('Execute approved merge').click();});
      expect(calls.some(c=>c.path.endsWith('/approved/execute')&&c.init?.method==='POST')).toBe(true);
    } finally {
      window.confirm=original;
      await act(async()=>{root.unmount();});
    }
  });


  it('submits an independent representative authority re-verification', async () => {
    Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
    const calls: {path:string; init?:RequestInit}[] = [];
    const authority = {
      id:'authority-old',relationship_id:'relationship-1',authority_type:'LEGAL_GUARDIAN',
      scopes:['CONSENT_DECISION'],verified_at:'2026-12-01T10:00:00Z',revoked_at:null
    };
    const call = async <T,>(path:string, init?:RequestInit):Promise<T> => {
      calls.push({path,init});
      if (path.endsWith('/relationships')) return [{id:'relationship-1',relationship_type:'GUARDIAN',contact_name:'Synthetic representative'}] as T;
      if (path.endsWith('/representative-authorities') && !init?.method) return [authority] as T;
      if (init?.method === 'POST') return {id:'authority-new'} as T;
      return [] as T;
    };
    const host=document.createElement('div');
    document.body.appendChild(host);
    const root=createRoot(host);
    await act(async()=>{root.render(createElement(PatientGovernanceWorkspace,{
      facilityId:'facility-1',
      patient:{id:'patient-1',medicalRecordNumber:'MRN-1',givenName:'Synthetic',familyName:'Patient'},
      call
    }));});
    const details=Array.from(host.querySelectorAll('details')).find(d=>d.querySelector('summary')?.textContent?.includes('Independently re-verify authority'))!;
    const form=details.querySelector('form')!;
    const set=(name:string,value:string)=>{
      const field=form.querySelector<HTMLInputElement|HTMLTextAreaElement|HTMLSelectElement>('[name="'+name+'"]')!;
      field.value=value;
    };
    set('evidence','SYNTHETIC-RECHECK-EVIDENCE');
    set('reason','Independent document review completed');
    await act(async()=>{form.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));});
    const post=calls.find(c=>c.path.endsWith('/authority-old/reverify')&&c.init?.method==='POST');
    expect(post).toBeTruthy();
    expect(JSON.parse(String(post!.init!.body))).toMatchObject({
      reason:'Independent document review completed',
      authority:{
        relationshipId:'relationship-1',
        authorityType:'LEGAL_GUARDIAN',
        scopes:['CONSENT_DECISION'],
        evidenceReference:'SYNTHETIC-RECHECK-EVIDENCE'
      }
    });
    await act(async()=>{root.unmount();});
  });

});
