// @vitest-environment jsdom
import {act} from 'react';
import {createElement} from 'react';
import {createRoot} from 'react-dom/client';
import {afterEach,describe,expect,it} from 'vitest';
import LaboratoryWorkspace from './LaboratoryWorkspace';

type Call=<T,>(path:string,init?:RequestInit)=>Promise<T>;
const facility='00000000-0000-0000-0000-000000000001';
const caseRow={id:'lab-case-1',order_id:'order-1',order_number:'LAB-SYN-1',patient_id:'patient-syn',status:'REQUESTED',specimen_reference:null};

describe('LaboratoryWorkspace lifecycle interactions',()=>{
 let root:ReturnType<typeof createRoot>,host:HTMLDivElement;
 afterEach(async()=>{if(root)await act(async()=>root.unmount());host?.remove();});

 it('registers, collects, receives, drafts and independently verifies a specimen result',async()=>{
  let row:{[key:string]:unknown}={...caseRow};
  const calls:Array<{path:string;init?:RequestInit}>=[];
  const result={id:'result-1',result_text:'Synthetic result',entered_by:'prescriber',verified_by:'reviewer',verified_at:'2026-12-27T10:00:00Z',amends_id:null};
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/worklist'))return [row] as T;
   if(path.endsWith('/cases')&&init?.method==='POST'){row={...caseRow};return {id:'lab-case-1'} as T;}
   if(path.endsWith('/specimen')){
    const payload=JSON.parse(String(init?.body));
    row={...row,status:payload.action==='COLLECT'?'COLLECTED':payload.action==='RECEIVE'?'RECEIVED':'REJECTED',specimen_reference:payload.action==='COLLECT'?payload.detail:row.specimen_reference};
    return undefined as T;
   }
   if(path.endsWith('/draft'))return undefined as T;
   if(path.endsWith('/verify')){row={...row,status:'FINAL'};return {id:'result-1'} as T;}
   if(path.endsWith('/results'))return [result] as T;
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(LaboratoryWorkspace,{facilityId:facility,call}));});

  const register=host.querySelector('form')!;
  (register.querySelector('[name="order"]') as HTMLInputElement).value='order-1';
  await act(async()=>register.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  expect(calls.some(c=>c.path.endsWith('/cases')&&c.init?.method==='POST')).toBe(true);

  let specimen=host.querySelector('article form')!;
  (specimen.querySelector('[name="action"]') as HTMLSelectElement).value='COLLECT';
  (specimen.querySelector('[name="detail"]') as HTMLInputElement).value='SYNTHETIC-TUBE-001';
  await act(async()=>specimen.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  expect(row.status).toBe('COLLECTED');

  specimen=host.querySelector('article form')!;
  (specimen.querySelector('[name="action"]') as HTMLSelectElement).value='RECEIVE';
  await act(async()=>specimen.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  expect(row.status).toBe('RECEIVED');

  const draft=Array.from(host.querySelectorAll('article form')).find(f=>f.querySelector('[name="result"]'))!;
  (draft.querySelector('[name="result"]') as HTMLTextAreaElement).value='Synthetic result';
  await act(async()=>draft.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const verify=Array.from(host.querySelectorAll('article button')).find(b=>b.textContent==='Independently verify')!;
  await act(async()=>verify.dispatchEvent(new MouseEvent('click',{bubbles:true})));
  expect(row.status).toBe('FINAL');
  expect(calls.some(c=>c.path.endsWith('/verify')&&c.init?.method==='POST')).toBe(true);
 });
 it('allows recollection after rejection with a new specimen reference',async()=>{
  let row:{[key:string]:unknown}={...caseRow};const references:string[]=[];
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   if(path.endsWith('/worklist'))return [row] as T;
   if(path.endsWith('/cases')&&init?.method==='POST'){row={...caseRow};return {id:'lab-case-1'} as T;}
   if(path.endsWith('/specimen')){const payload=JSON.parse(String(init?.body));if(payload.action==='COLLECT'){references.push(payload.detail);row={...row,status:'COLLECTED',specimen_reference:payload.detail};}else if(payload.action==='REJECT'){row={...row,status:'REJECTED'};}return undefined as T;}
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(LaboratoryWorkspace,{facilityId:facility,call}));});
  const register=host.querySelector('form')!;(register.querySelector('[name="order"]') as HTMLInputElement).value='order-1';
  await act(async()=>register.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  let specimen=host.querySelector('article form')!;
  (specimen.querySelector('[name="action"]') as HTMLSelectElement).value='COLLECT';
  (specimen.querySelector('[name="detail"]') as HTMLInputElement).value='SYNTHETIC-TUBE-FIRST';
  await act(async()=>specimen.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  specimen=host.querySelector('article form')!;
  (specimen.querySelector('[name="action"]') as HTMLSelectElement).value='REJECT';
  (specimen.querySelector('[name="detail"]') as HTMLInputElement).value='Synthetic specimen rejected';
  await act(async()=>specimen.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  expect(row.status).toBe('REJECTED');
  specimen=host.querySelector('article form')!;
  expect(Array.from(specimen.querySelectorAll('option')).some(o=>o.value==='COLLECT')).toBe(true);
  (specimen.querySelector('[name="action"]') as HTMLSelectElement).value='COLLECT';
  (specimen.querySelector('[name="detail"]') as HTMLInputElement).value='SYNTHETIC-TUBE-RECOLLECTED';
  await act(async()=>specimen.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  expect(row.status).toBe('COLLECTED');
  expect(references).toEqual(['SYNTHETIC-TUBE-FIRST','SYNTHETIC-TUBE-RECOLLECTED']);
 });
});
