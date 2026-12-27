// @vitest-environment jsdom
import {act} from 'react';
import {createElement} from 'react';
import {createRoot} from 'react-dom/client';
import {afterEach,describe,expect,it} from 'vitest';
import PharmacyWorkspace from './PharmacyWorkspace';

type Call=<T,>(path:string,init?:RequestInit)=>Promise<T>;
const facility='00000000-0000-0000-0000-000000000001';
const prescription={id:'rx-1',status:'PENDING',name:'Synthetic medicine',strength:'10 mg',patient_id:'patient-1',quantity:'2',instructions:'Synthetic dose'};
const lot={id:'lot-1',name:'Synthetic medicine',lot_number:'LOT-1',expiry_date:'2099-12-31',balance:'10',expired:false};

describe('PharmacyWorkspace browser interactions',()=>{
 let root:ReturnType<typeof createRoot>,host:HTMLDivElement;
 afterEach(async()=>{if(root)await act(async()=>root.unmount());host?.remove();});
 it('submits independent review and dispensing actions from the worklist',async()=>{
  let currentRx:{id:string;status:string;name:string;strength:string;patient_id:string;quantity:string;instructions:string;dispensed_quantity?:string}={...prescription};let ledgerRows:Array<{id:string;kind:string;quantity:string;lot_id:string;reason:string}>=[];const calls:Array<{path:string;init?:RequestInit}>=[];
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/catalog')&&init?.method!=='POST')return [] as T;
   if(path.endsWith('/inventory'))return [lot] as T;
   if(path.endsWith('/ledger'))return ledgerRows as T;
   if(path.endsWith('/prescriptions')&&init?.method==='POST')return {id:'new-rx'} as T;
   if(path.endsWith('/prescriptions'))return [currentRx] as T;
   if(path.endsWith('/review')){currentRx={...currentRx,status:JSON.parse(String(init?.body)).approve?'APPROVED':'REJECTED'};return undefined as T;}
   if(path.endsWith('/dispense')){currentRx={...currentRx,status:'PARTIALLY_DISPENSED',dispensed_quantity:'1'};ledgerRows=[{id:'movement-1',kind:'DISPENSE',quantity:'1',lot_id:'lot-1',reason:'Prescription dispensing'}];return {movementId:'movement-1'} as T;}
   if(path.endsWith('/returns'))return {id:'return-1'} as T;
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacyWorkspace,{facilityId:facility,call}));});
  const review=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('select[name="decision"]')&&f.querySelector('input[name="note"]'));
  expect(review).toBeTruthy();
  const note=review!.querySelector<HTMLInputElement>('input[name="note"]')!;
  note.value='Synthetic independent check';
  await act(async()=>{review!.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));});
  const reviewCall=calls.find(c=>c.path.endsWith('/review'));
  expect(reviewCall).toBeTruthy();
  expect(JSON.parse(String(reviewCall!.init?.body))).toMatchObject({approve:true,note:'Synthetic independent check'});
  const dispense=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('button')?.textContent?.includes('Record dispensing'));
  expect(dispense).toBeTruthy();
  dispense!.querySelector<HTMLSelectElement>('select[name="lotId"]')!.value='lot-1';
  dispense!.querySelector<HTMLInputElement>('input[name="quantity"]')!.value='1';
  dispense!.querySelector<HTMLInputElement>('input[name="key"]')!.value='browser-dispense-1';
  await act(async()=>{dispense!.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));});
  const dispenseCall=calls.find(c=>c.path.endsWith('/dispense'));
  expect(dispenseCall).toBeTruthy();
  expect(JSON.parse(String(dispenseCall!.init?.body))).toEqual({lotId:'lot-1',quantity:'1',idempotencyKey:'browser-dispense-1'});
  const returnForm=Array.from(host.querySelectorAll('article')).find(a=>a.textContent?.includes('Prescription dispensing'))?.querySelector('form')??null;
  expect(returnForm).toBeTruthy();
  returnForm!.querySelector<HTMLInputElement>('input[name="quantity"]')!.value='0.5';
  returnForm!.querySelector<HTMLInputElement>('input[name="reason"]')!.value='Synthetic unused medicine';
  returnForm!.querySelector<HTMLInputElement>('input[name="key"]')!.value='browser-return-1';
  returnForm!.querySelector<HTMLInputElement>('input[name="confirmedUnadministered"]')!.checked=true;
  await act(async()=>{returnForm!.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));});
  const returnCall=calls.find(c=>c.path.endsWith('/returns'));
  expect(returnCall).toBeTruthy();
  expect(JSON.parse(String(returnCall!.init?.body))).toEqual({quantity:'0.5',reason:'Synthetic unused medicine',
   confirmedUnadministered:true,condition:'UNKNOWN',storageIntegrityConfirmed:false,restockRequested:false,
   restockApprovalNote:null,idempotencyKey:'browser-return-1'});
 });
 it('cancels an unfilled prescription with a reason',async()=>{
  let current={...prescription};const calls:Array<{path:string;init?:RequestInit}>=[];
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/catalog'))return [] as T;
   if(path.endsWith('/inventory'))return [lot] as T;
   if(path.endsWith('/ledger'))return [] as T;
   if(path.endsWith('/prescriptions')&&init?.method!=='POST')return [current] as T;
   if(path.endsWith('/cancel')){current={...current,status:'CANCELLED'};return undefined as T;}
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacyWorkspace,{facilityId:facility,call}));});
  const form=Array.from(host.querySelectorAll('article form')).find(f=>f.querySelector('input[name="reason"]'));
  expect(form).toBeTruthy();
  form!.querySelector<HTMLInputElement>('input[name="reason"]')!.value='Synthetic duplicate order';
  await act(async()=>{form!.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));});
  const cancelCall=calls.find(c=>c.path.endsWith('/cancel'));
  expect(cancelCall).toBeTruthy();
  expect(JSON.parse(String(cancelCall!.init?.body))).toEqual({reason:'Synthetic duplicate order'});
  expect(host.textContent).toContain('CANCELLED');
 });
 it('surfaces server failures without showing a success message',async()=>{
  const call=(async <T,>(path:string):Promise<T>=>{
   if(path.endsWith('/catalog'))throw new Error('permission denied');
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacyWorkspace,{facilityId:facility,call}));});
  expect(host.textContent).toContain('permission denied');
  expect(host.textContent).not.toContain('Saved successfully');
 });

 it('submits all prescriber-authored directions in a signed prescription',async()=>{
  const calls:Array<{path:string;init?:RequestInit}>=[];
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/catalog')&&init?.method!=='POST')return [{id:'med-1',code:'SYN-1',name:'Synthetic medicine',strength:'10 mg',unit:'tablet',active:true}] as T;
   if(path.endsWith('/inventory'))return [] as T;
   if(path.endsWith('/ledger'))return [] as T;
   if(path.endsWith('/prescriptions')&&init?.method!=='POST')return [] as T;
   if(path.endsWith('/prescriptions')&&init?.method==='POST')return {id:'rx-new'} as T;
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacyWorkspace,{facilityId:facility,call}));});
  const form=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('input[name="doseInstruction"]'));
  expect(form).toBeTruthy();
  const values:Record<string,string>={
   patientId:'patient-synthetic',encounterId:'encounter-synthetic',medicationId:'med-1',quantity:'2',
   doseInstruction:'1 tablet',routeCode:'ORAL',frequencyInstruction:'once daily',
   durationInstruction:'5 days',instructions:'Synthetic prescriber note'
  };
  for(const [name,value] of Object.entries(values)){
   const field=form!.querySelector<HTMLInputElement|HTMLSelectElement>('[name="'+name+'"]')!;
   field.value=value;
  }
  await act(async()=>{form!.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));});
  const post=calls.find(x=>x.path.endsWith('/prescriptions')&&x.init?.method==='POST');
  expect(post).toBeTruthy();
  expect(JSON.parse(String(post!.init!.body))).toMatchObject(values);
  expect(JSON.parse(String(post!.init!.body))).toMatchObject({
   doseAmount:null,doseUnit:null,frequencyPerDay:null,durationDays:null
  });
 });


 it('loads a patient medication history with signed directions and dispense facts',async()=>{
  const calls:Array<{path:string;init?:RequestInit}>=[];
  const historyRow={id:'rx-history-1',status:'PARTIALLY_DISPENSED',name:'Synthetic medicine',strength:'10 mg',
   dose_instruction:'1 tablet',route_code:'ORAL',frequency_instruction:'once daily',duration_instruction:'5 days',
   prescribed_at:'2026-12-26T10:00:00Z',signed_by:'prescriber-1',ledger_dispensed_quantity:'1',returned_quantity:'0',
   instructions:'Synthetic history note'};
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/catalog'))return [] as T;
   if(path.endsWith('/inventory'))return [lot] as T;
   if(path.endsWith('/ledger'))return [] as T;
   if(path.endsWith('/prescriptions'))return [] as T;
   if(path.endsWith('/medication-history'))return [historyRow] as T;
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacyWorkspace,{facilityId:facility,call}));});
  const form=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="historyPatientId"]'))!;
  (form.querySelector('[name="historyPatientId"]') as HTMLInputElement).value='patient-1';
  await act(async()=>form.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  expect(calls.some(x=>x.path.endsWith('/patients/patient-1/medication-history'))).toBe(true);
  expect(host.textContent).toContain('once daily');
  expect(host.textContent).toContain('dispensed 1');
 });


 it('records medication administration against an authorized dispense movement',async()=>{
  const calls:Array<{path:string;init?:RequestInit}>=[];
  const workItem={dispense_movement_id:'movement-dispensed-1',dispensed_quantity:'2',
   prescription_id:'rx-1',patient_id:'patient-1',dose_instruction:'1 tablet',route_code:'ORAL',
   frequency_instruction:'once daily',duration_instruction:'2 days',name:'Synthetic medicine',
   strength:'10 mg',lot_number:'LOT-1',administered_quantity:'0',returned_quantity:'0',available_quantity:'2'};
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/catalog'))return [] as T;
   if(path.endsWith('/inventory'))return [lot] as T;
   if(path.endsWith('/ledger'))return [] as T;
   if(path.endsWith('/prescriptions'))return [prescription] as T;
   if(path.endsWith('/administrations/worklist'))return [workItem] as T;
   if(path.endsWith('/administrations'))return {id:'admin-event-1'} as T;
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacyWorkspace,{facilityId:facility,call}));});
  const form=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="outcome"]'))!;
  (form.querySelector('[name="quantity"]') as HTMLInputElement).value='0.5';
  (form.querySelector('[name="routeCode"]') as HTMLInputElement).value='ORAL';
  (form.querySelector('[name="reason"]') as HTMLInputElement).value='Administered and observed';
  (form.querySelector('[name="key"]') as HTMLInputElement).value='mar-browser-1';
  await act(async()=>form.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const post=calls.find(x=>x.path.endsWith('/movement-dispensed-1/administrations')&&x.init?.method==='POST');
  expect(post).toBeTruthy();
  expect(JSON.parse(String(post!.init!.body))).toEqual({
   outcome:'ADMINISTERED',quantity:'0.5',routeCode:'ORAL',reason:'Administered and observed',idempotencyKey:'mar-browser-1'
  });
 });


 it('submits a substitution request and captures the prescriber decision',async()=>{
  const calls:Array<{path:string;init?:RequestInit}>=[];
  let substitutionStatus='PENDING';
  const meds=[{id:'med-original',code:'SYN-A',name:'Original medicine',strength:'10 mg',unit:'tablet',active:true},
   {id:'med-substitute',code:'SYN-B',name:'Approved alternative',strength:'5 mg',unit:'tablet',active:true}];
  const rx={id:'rx-sub',status:'APPROVED',patient_id:'patient-1',medication_id:'med-original',
   name:'Original medicine',strength:'10 mg',quantity:'2',dispensed_quantity:'0',
   dose_instruction:'1 tablet',route_code:'ORAL',frequency_instruction:'once daily',duration_instruction:'2 days',
   instructions:'Synthetic substitution directions'};
  const sub={id:'sub-1',patient_id:'patient-1',prescription_id:'rx-sub',original_name:'Original medicine',
   original_strength:'10 mg',substitute_name:'Approved alternative',substitute_strength:'5 mg',
   reason:'Original unavailable',status:substitutionStatus};
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/catalog'))return meds as T;
   if(path.endsWith('/inventory'))return [] as T;
   if(path.endsWith('/prescriptions'))return [rx] as T;
   if(path.endsWith('/ledger'))return [] as T;
   if(path.endsWith('/administrations/worklist'))return [] as T;
   if(path.endsWith('/substitution-requests')&&init?.method!=='POST')return [{...sub,status:substitutionStatus}] as T;
   if(path.endsWith('/prescriptions/rx-sub/substitution-requests'))return {id:'sub-1'} as T;
   if(path.endsWith('/substitution-requests/sub-1/decision')){substitutionStatus='APPROVED';return undefined as T;}
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacyWorkspace,{facilityId:facility,call}));});
  const requestForm=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="substituteMedicationId"]'))!;
  (requestForm.querySelector('[name="substituteMedicationId"]') as HTMLSelectElement).value='med-substitute';
  (requestForm.querySelector('[name="substitutionReason"]') as HTMLInputElement).value='Original unavailable';
  (requestForm.querySelector('[name="substitutionKey"]') as HTMLInputElement).value='sub-browser-1';
  await act(async()=>requestForm.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const requestPost=calls.find(x=>x.path.endsWith('/prescriptions/rx-sub/substitution-requests')&&x.init?.method==='POST');
  expect(JSON.parse(String(requestPost?.init?.body))).toEqual({
   substituteMedicationId:'med-substitute',reason:'Original unavailable',idempotencyKey:'sub-browser-1'
  });
  const decisionForm=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="decision"]')&&f.querySelector('[name="decisionNote"]'))!;
  (decisionForm.querySelector('[name="decision"]') as HTMLSelectElement).value='APPROVE';
  (decisionForm.querySelector('[name="decisionNote"]') as HTMLInputElement).value='Approved by original prescriber';
  await act(async()=>decisionForm.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const decisionPost=calls.find(x=>x.path.endsWith('/substitution-requests/sub-1/decision')&&x.init?.method==='POST');
  expect(JSON.parse(String(decisionPost?.init?.body))).toEqual({decision:'APPROVE',note:'Approved by original prescriber'});
  expect(host.textContent).toContain('Approved by original prescriber. Dispense only the approved substitute.');
 });

 it('submits structured dose safeguards and records a medication allergy',async()=>{
  const calls:Array<{path:string;init?:RequestInit}>=[];
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/catalog')&&init?.method!=='POST')return [{id:'med-1',code:'SYN-1',name:'Synthetic medicine',strength:'10 mg',unit:'tablet',active:true}] as T;
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacyWorkspace,{facilityId:facility,call}));});
  const prescription=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="doseInstruction"]'))!;
  const prescriptionValues:Record<string,string>={
   patientId:'patient-synthetic',encounterId:'encounter-synthetic',quantity:'1',
   doseInstruction:'2 mg',routeCode:'ORAL',frequencyInstruction:'twice daily',
   durationInstruction:'5 days',doseAmount:'2',doseUnit:'mg',frequencyPerDay:'2',
   durationDays:'5',instructions:'Synthetic governed prescription'
  };
  for(const [name,value] of Object.entries(prescriptionValues)){
   const field=prescription.querySelector<HTMLInputElement|HTMLSelectElement>('[name="'+name+'"]')!;
   field.value=value;
  }
  await act(async()=>prescription.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const prescriptionPost=calls.find(x=>x.path.endsWith('/prescriptions')&&x.init?.method==='POST');
  expect(JSON.parse(String(prescriptionPost?.init?.body))).toMatchObject({
   doseAmount:'2',doseUnit:'mg',frequencyPerDay:'2',durationDays:'5'
  });

  const allergy=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="allergyPatientId"]'))!;
  const allergyValues:Record<string,string>={allergyPatientId:'patient-synthetic',medicationId:'med-1',
   allergenCode:'SYN-ALLERGEN',allergenLabel:'Synthetic medicine',reaction:'Synthetic rash',severity:'SEVERE'};
  for(const [name,value] of Object.entries(allergyValues)){
   const field=allergy.querySelector<HTMLInputElement|HTMLSelectElement>('[name="'+name+'"]')!;
   field.value=value;
  }
  await act(async()=>allergy.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const allergyPost=calls.find(x=>x.path.endsWith('/safety/patients/patient-synthetic/allergies'));
  expect(JSON.parse(String(allergyPost?.init?.body))).toMatchObject({
   medicationId:'med-1',allergenCode:'SYN-ALLERGEN',severity:'SEVERE'
  });
 });

});
