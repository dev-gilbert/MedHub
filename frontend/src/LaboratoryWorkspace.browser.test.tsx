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

  const register=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="order"]'))!;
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
  (draft.querySelector('[name="criticalFlag"]') as HTMLInputElement).checked=true;
  (draft.querySelector('[name="criticalReason"]') as HTMLInputElement).value='Synthetic critical threshold review';
  await act(async()=>draft.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const draftCall=calls.find(c=>c.path.endsWith('/draft'));
  expect(JSON.parse(String(draftCall?.init?.body))).toMatchObject({
   resultText:'Synthetic result',criticalFlag:true,criticalReason:'Synthetic critical threshold review'
  });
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
  const register=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="order"]'))!;(register.querySelector('[name="order"]') as HTMLInputElement).value='order-1';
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

 it('requires the ordering clinician to acknowledge a critical result',async()=>{
  let notification:{id:string;status:string;order_number:string;patient_id:string;critical_reason:string;result_text:string}={
   id:'critical-1',status:'PENDING',order_number:'LAB-SYN-CRITICAL',patient_id:'patient-syn',
   critical_reason:'Synthetic critical threshold review',result_text:'Synthetic critical result'
  };
  const calls:Array<{path:string;init?:RequestInit}>=[];
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/worklist'))return [] as T;
   if(path.endsWith('/metrics/turnaround'))return {} as T;
   if(path.endsWith('/critical-notifications')&&init?.method!=='POST')return [notification] as T;
   if(path.endsWith('/acknowledge')){notification={...notification,status:'ACKNOWLEDGED'};return undefined as T;}
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(LaboratoryWorkspace,{facilityId:facility,call}));});
  expect(host.textContent).toContain('Synthetic critical threshold review');
  const form=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="acknowledgementNote"]'))!;
  (form.querySelector('[name="acknowledgementNote"]') as HTMLInputElement).value='Reviewed with patient and action documented';
  await act(async()=>form.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const post=calls.find(x=>x.path.endsWith('/critical-1/acknowledge')&&x.init?.method==='POST');
  expect(post).toBeTruthy();
  expect(JSON.parse(String(post!.init!.body))).toEqual({note:'Reviewed with patient and action documented'});
  expect(notification.status).toBe('ACKNOWLEDGED');
 });


 it('submits numeric results with the pinned catalogue unit',async()=>{
  const row={...caseRow,status:'RECEIVED',result_type:'NUMERIC',unit:'mmol/L',
   reference_range_text:'3.5 - 5.5 mmol/L',reference_low:'3.5',reference_high:'5.5',
   critical_low:'2.0',critical_high:'7.0',test_name:'Synthetic numeric test'};
  const calls:Array<{path:string;init?:RequestInit}>=[];
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/worklist'))return [row] as T;
   if(path.endsWith('/metrics/turnaround'))return {} as T;
   if(path.endsWith('/critical-notifications'))return [] as T;
   if(path.endsWith('/catalog'))return [] as T;
   return undefined as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(LaboratoryWorkspace,{facilityId:facility,call}));});
  const draft=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="numericValue"]'))!;
  (draft.querySelector('[name="numericValue"]') as HTMLInputElement).value='1.5';
  (draft.querySelector('[name="unit"]') as HTMLInputElement).value='mmol/L';
  await act(async()=>draft.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const post=calls.find(x=>x.path.endsWith('/draft'));
  expect(JSON.parse(String(post?.init?.body))).toMatchObject({
   resultText:'',numericValue:'1.5',unit:'mmol/L',criticalFlag:false
  });
 });

 it('creates and independently approves a versioned laboratory catalogue entry',async()=>{
  const calls:Array<{path:string;init?:RequestInit}>=[];
  let status='DRAFT';
  const version={id:'catalog-version-1',test_code:'SYN-TEST',display_name:'Synthetic test',
   specimen_type:'SERUM',result_type:'TEXT',unit:null,reference_range_text:'Synthetic range',
   version_number:1,service_name:'Synthetic service',status};
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/worklist'))return [] as T;
   if(path.endsWith('/metrics/turnaround'))return {} as T;
   if(path.endsWith('/critical-notifications'))return [] as T;
   if(path.endsWith('/catalog/services'))return [{service_id:'service-1',service_version_id:'service-version-1',service_code:'SYN-SVC',service_name:'Synthetic service',version_number:1}] as T;
   if(path.endsWith('/catalog')&&init?.method!=='POST')return [{...version,status}] as T;
   if(path.endsWith('/catalog')&&init?.method==='POST')return {id:'catalog-version-1'} as T;
   if(path.endsWith('/catalog/catalog-version-1/approve')){status='APPROVED';return undefined as T;}
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(LaboratoryWorkspace,{facilityId:facility,call}));});
  const create=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="serviceVersion"]'))!;
  const values:Record<string,string>={testCode:'SYN-TEST',displayName:'Synthetic test',
   specimenType:'SERUM',referenceRangeText:'Synthetic range'};
  Object.entries(values).forEach(([name,value])=>{(create.querySelector('[name="'+name+'"]') as HTMLInputElement).value=value;});
  (create.querySelector('[name="serviceVersion"]') as HTMLSelectElement).value='service-1|service-version-1';
  (create.querySelector('[name="resultType"]') as HTMLSelectElement).value='TEXT';
  await act(async()=>create.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const createPost=calls.find(x=>x.path.endsWith('/catalog')&&x.init?.method==='POST');
  expect(JSON.parse(String(createPost?.init?.body))).toMatchObject({
   serviceId:'service-1',serviceVersionId:'service-version-1',testCode:'SYN-TEST',resultType:'TEXT'
  });
  const approve=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="catalogNote"]'))!;
  (approve.querySelector('[name="catalogNote"]') as HTMLInputElement).value='Independent clinical approval';
  await act(async()=>approve.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const approvePost=calls.find(x=>x.path.endsWith('/catalog/catalog-version-1/approve')&&x.init?.method==='POST');
  expect(JSON.parse(String(approvePost?.init?.body))).toEqual({note:'Independent clinical approval'});
  expect(host.textContent).toContain('APPROVED');
 });

 it('acknowledges escalated critical results and records analyzer review decisions',async()=>{
  const calls:Array<{path:string;init?:RequestInit}>=[];
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/worklist'))return [] as T;
   if(path.endsWith('/metrics/turnaround'))return {} as T;
   if(path.endsWith('/critical-notifications'))return [] as T;
   if(path.endsWith('/catalog')||path.endsWith('/catalog/services')||path.endsWith('/panels'))return [] as T;
   if(path.endsWith('/critical-escalations'))return [{id:'escalation-1',escalation_level:1,status:'PENDING',
    order_number:'SYN-ORDER',patient_id:'SYN-PATIENT',critical_reason:'Synthetic critical result',
    result_text:'7.2',delivered_at:'2026-12-27T10:00:00Z'}] as T;
   if(path.endsWith('/integrations/review-queue'))return [{id:'analyzer-message-1',adapter_code:'SYN-ANALYZER',
    external_message_id:'MSG-1',specimen_reference:'SYN-SPECIMEN',external_test_code:'SYN-GLU',
    result_value:'7.2',result_unit:'mmol/L',status:'READY_FOR_REVIEW'}] as T;
   return undefined as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(LaboratoryWorkspace,{facilityId:facility,call}));});
  expect(host.textContent).toContain('Backup critical-result escalation inbox');
  expect(host.textContent).toContain('Analyzer integration review queue');

  const escalation=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="escalationNote"]'))!;
  (escalation.querySelector('[name="escalationNote"]') as HTMLInputElement).value='Synthetic clinical action recorded';
  await act(async()=>escalation.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const ack=calls.find(x=>x.path.endsWith('/critical-escalations/escalation-1/acknowledge'));
  expect(JSON.parse(String(ack?.init?.body))).toEqual({note:'Synthetic clinical action recorded'});

  const review=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="reviewNote"]'))!;
  (review.querySelector('[name="accept"]') as HTMLSelectElement).value='true';
  (review.querySelector('[name="reviewNote"]') as HTMLInputElement).value='Synthetic analyzer review completed';
  await act(async()=>review.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const decision=calls.find(x=>x.path.endsWith('/integrations/messages/analyzer-message-1/decision'));
  expect(JSON.parse(String(decision?.init?.body))).toEqual({accept:true,note:'Synthetic analyzer review completed'});
 });

});
