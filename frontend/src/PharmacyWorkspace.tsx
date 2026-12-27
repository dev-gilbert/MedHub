import {useCallback,useEffect,useState} from 'react';
import type {FormEvent} from 'react';
type Call=<T,>(path:string,init?:RequestInit)=>Promise<T>;
type Row={id:string;status?:string;[key:string]:unknown};
export default function PharmacyWorkspace({facilityId,call}:{facilityId:string;call:Call}){
 const base='/api/v1/facilities/'+facilityId+'/pharmacy';
 const [catalog,setCatalog]=useState<Row[]>([]),[lots,setLots]=useState<Row[]>([]),[rx,setRx]=useState<Row[]>([]),[ledger,setLedger]=useState<Row[]>([]),[history,setHistory]=useState<Row[]>([]),[administrations,setAdministrations]=useState<Row[]>([]),[administrationHistory,setAdministrationHistory]=useState<Row[]>([]),[substitutionRequests,setSubstitutionRequests]=useState<Row[]>([]),[formularyRules,setFormularyRules]=useState<Row[]>([]),[interactionRules,setInteractionRules]=useState<Row[]>([]),[doseLimits,setDoseLimits]=useState<Row[]>([]),[allergies,setAllergies]=useState<Row[]>([]),[returnPolicies,setReturnPolicies]=useState<Row[]>([]);
 const [busy,setBusy]=useState(false),[error,setError]=useState(''),[notice,setNotice]=useState('');
 const load=useCallback(async()=>{try{const [a,b,c,d,e,f,g,h,i,returnPolicyRows]=await Promise.all([call<Row[]>(base+'/catalog'),call<Row[]>(base+'/inventory'),call<Row[]>(base+'/prescriptions'),call<Row[]>(base+'/ledger'),call<Row[]>(base+'/administrations/worklist'),call<Row[]>(base+'/substitution-requests'),call<Row[]>(base+'/safety/formulary-rules').catch(()=>[]),call<Row[]>(base+'/safety/interaction-rules').catch(()=>[]),call<Row[]>(base+'/safety/dose-limits').catch(()=>[]),call<Row[]>(base+'/safety/return-policies').catch(()=>[])]);setCatalog(a);setLots(b);setRx(c);setLedger(d);setAdministrations(e);setSubstitutionRequests(f);setFormularyRules(g);setInteractionRules(h);setDoseLimits(i);setReturnPolicies(returnPolicyRows??[]);}catch(e){setError(String(e));}},[base,call]);
 useEffect(()=>{void load();},[load]);
 async function submit(e:FormEvent<HTMLFormElement>,path:string,build:(d:FormData)=>object){
  e.preventDefault();const form=e.currentTarget;setBusy(true);setError('');setNotice('');
  try{await call(base+path,{method:'POST',body:JSON.stringify(build(new FormData(form)))});form.reset();await load();setNotice('Saved successfully.');}catch(x){setError(String(x));}finally{setBusy(false);}
 }
 async function loadMedicationHistory(e:FormEvent<HTMLFormElement>) {
  e.preventDefault();const form=e.currentTarget;const patientId=String(new FormData(form).get('historyPatientId')??'');
  setBusy(true);setError('');setHistory([]);setAdministrationHistory([]);
  try{const [medications,events,allergyRows]=await Promise.all([call<Row[]>(base+'/patients/'+patientId+'/medication-history'),call<Row[]>(base+'/patients/'+patientId+'/administration-history'),call<Row[]>(base+'/safety/patients/'+patientId+'/allergies').catch(()=>[])]);setHistory(medications);setAdministrationHistory(events);setAllergies(allergyRows);}
  catch(e){setError(String(e));}
  finally{setBusy(false);}
 }
 const val=(d:FormData,k:string)=>String(d.get(k)??'');
 const medSelect=<select name="medicationId" required><option value="">Select medication</option>{catalog.map(m=><option key={m.id} value={m.id}>{String(m.name)} {String(m.strength)}</option>)}</select>;
 const lotSelect=<select name="lotId" required><option value="">Select lot</option>{lots.map(l=><option key={l.id} value={l.id}>{String(l.name)} · {String(l.lot_number)} · {String(l.expiry_date)} · {String(l.balance)}</option>)}</select>;
 const dispenseLotSelect=<select name="lotId" required><option value="">Select available unexpired lot</option>{lots.filter(l=>!l.expired&&Number(l.balance)>0).map(l=><option key={l.id} value={l.id}>{String(l.name)} · {String(l.lot_number)} · expires {String(l.expiry_date)} · {String(l.balance)} available</option>)}</select>;
 return <section className="panel"><div className="split-heading"><h2>Pharmacy & inventory</h2><button className="quiet" onClick={()=>void load()}>Refresh</button></div>
 <p>Facility-scoped pharmacy. Use synthetic patient data only.</p>
 {error&&<p role="alert" className="error">{error}</p>}{notice&&<p role="status">{notice}</p>}
 <h3>Medication catalog</h3><form className="inline-form" onSubmit={e=>submit(e,'/catalog',d=>({code:val(d,'code'),name:val(d,'name'),strength:val(d,'strength'),unit:val(d,'unit')}))}>
 {['code','name','strength','unit'].map(k=><input key={k} name={k} placeholder={k} required/>)}<button disabled={busy}>Add medication</button></form>
 {catalog.map(m=><p key={m.id}>{String(m.code)} · {String(m.name)} · {String(m.strength)} · {String(m.unit)}</p>)}
 <h3>Register lot</h3><form className="inline-form" onSubmit={e=>submit(e,'/lots',d=>({medicationId:val(d,'medicationId'),lotNumber:val(d,'lotNumber'),expiryDate:val(d,'expiryDate')}))}>
 {medSelect}<input name="lotNumber" placeholder="Lot number" required/><input name="expiryDate" type="date" required/><button disabled={busy}>Register lot</button></form>
 <h3>Stock movement</h3><form className="inline-form" onSubmit={e=>submit(e,'/movements',d=>({lotId:val(d,'lotId'),kind:val(d,'kind'),quantity:val(d,'quantity'),reason:val(d,'reason'),confirmedUnadministered:val(d,'confirmedUnadministered')==='on',idempotencyKey:val(d,'key')}))}>
 {lotSelect}<select name="kind"><option>RECEIPT</option><option>ADJUST_IN</option><option>ADJUST_OUT</option></select><input name="quantity" type="number" min="0.001" step="0.001" required placeholder="Quantity"/><input name="reason" required placeholder="Reason"/><input name="key" required placeholder="Unique request key"/><button disabled={busy}>Record movement</button></form>
 <h3>Lot balances</h3>{lots.map(l=><p key={l.id}>{String(l.name)} · {String(l.lot_number)} · expires {String(l.expiry_date)} · balance {String(l.balance)} {l.expired?'(expired)':''}</p>)}
 <h3>New prescription</h3><form className="inline-form" onSubmit={e=>submit(e,'/prescriptions',d=>({patientId:val(d,'patientId'),encounterId:val(d,'encounterId'),medicationId:val(d,'medicationId'),quantity:val(d,'quantity'),doseInstruction:val(d,'doseInstruction'),routeCode:val(d,'routeCode'),frequencyInstruction:val(d,'frequencyInstruction'),durationInstruction:val(d,'durationInstruction'),instructions:val(d,'instructions'),doseAmount:val(d,'doseAmount')||null,doseUnit:val(d,'doseUnit')||null,frequencyPerDay:val(d,'frequencyPerDay')||null,durationDays:val(d,'durationDays')||null}))}>
 <input name="patientId" placeholder="Patient UUID" required/><input name="encounterId" placeholder="Encounter UUID" required/>{medSelect}
 <input name="quantity" type="number" min="0.001" step="0.001" required placeholder="Total quantity"/>
 <input name="doseInstruction" placeholder="Dose as prescribed" required maxLength={160}/>
 <input name="routeCode" placeholder="Route (prescriber-selected)" required maxLength={40}/>
 <input name="frequencyInstruction" placeholder="Frequency as prescribed" required maxLength={120}/>
 <input name="durationInstruction" placeholder="Duration as prescribed" required maxLength={120}/>
 <input name="doseAmount" type="number" min="0.0001" step="0.0001" placeholder="Structured single dose (when governed)"/>
 <input name="doseUnit" placeholder="Structured dose unit (when governed)"/>
 <input name="frequencyPerDay" type="number" min="0.01" step="0.01" placeholder="Doses per day (when governed)"/>
 <input name="durationDays" type="number" min="1" step="1" placeholder="Duration in days (when governed)"/>
 <input name="instructions" placeholder="Additional prescriber instructions" required maxLength={4000}/>
 <button disabled={busy}>Sign and submit prescription</button></form>
 <h3>Record medication allergy</h3>
 <form className="inline-form" onSubmit={e=>submit(e,'/safety/patients/'+val(new FormData(e.currentTarget),'allergyPatientId')+'/allergies',d=>({medicationId:val(d,'medicationId'),allergenCode:val(d,'allergenCode'),allergenLabel:val(d,'allergenLabel'),reaction:val(d,'reaction'),severity:val(d,'severity')}))}>
 <input name="allergyPatientId" placeholder="Patient UUID" required/>{medSelect}
 <input name="allergenCode" placeholder="Allergen code" required/>
 <input name="allergenLabel" placeholder="Allergen label" required/>
 <input name="reaction" placeholder="Observed reaction" required/>
 <select name="severity"><option>UNKNOWN</option><option>MILD</option><option>MODERATE</option><option>SEVERE</option><option>LIFE_THREATENING</option></select>
 <button disabled={busy}>Record allergy</button></form>
 {allergies.length>0&&<section className="panel" aria-label="Patient medication allergies">
  <h3>Patient allergy history</h3>
  {allergies.map(a=><article className="list-row" key={String(a.id)}>
   <strong>{String(a.allergen_label)} · {String(a.severity)} · {String(a.status)}</strong>
   <small>{String(a.name)} {String(a.strength)} · {String(a.reaction)} · recorded {String(a.recorded_at)}</small>
   {a.status==='ACTIVE'&&<form className="inline-form" onSubmit={e=>submit(e,'/safety/allergies/'+String(a.id)+'/resolve',d=>({note:val(d,'resolutionNote')}))}>
    <input name="resolutionNote" placeholder="Clinical resolution note" required/>
    <button disabled={busy}>Resolve allergy record</button>
   </form>}
  </article>)}
 </section>}
 <section className="panel" aria-label="Facility pharmacy formulary governance">
  <h3>Facility formulary rules</h3>
  <form className="inline-form" onSubmit={e=>submit(e,'/safety/formulary-rules',d=>({medicationId:val(d,'medicationId'),decision:val(d,'decision'),clinicalNote:val(d,'clinicalNote')}))}>
   {medSelect}<select name="decision"><option>APPROVED</option><option>RESTRICTED</option><option>EXCLUDED</option></select>
   <input name="clinicalNote" placeholder="Facility clinical formulary rationale" required/>
   <button disabled={busy}>Create formulary draft</button>
  </form>
  {formularyRules.map(r=><article className="list-row" key={String(r.id)}>
   <strong>{String(r.name)} {String(r.strength)} · {String(r.decision)} · {String(r.status)}</strong>
   <small>{String(r.clinical_note)}</small>
   {r.status==='DRAFT'&&<form className="inline-form" onSubmit={e=>submit(e,'/safety/formulary-rules/'+String(r.id)+'/approve',d=>({note:val(d,'approvalNote')}))}>
    <input name="approvalNote" placeholder="Independent pharmacist approval" required/>
    <button disabled={busy}>Approve formulary rule</button>
   </form>}
  </article>)}
 </section>
 <section className="panel" aria-label="Medication interaction governance">
  <h3>Medication interaction rules</h3>
  <form className="inline-form" onSubmit={e=>submit(e,'/safety/interaction-rules',d=>({medicationAId:val(d,'medicationAId'),medicationBId:val(d,'medicationBId'),severity:val(d,'severity'),action:val(d,'action'),clinicalNote:val(d,'clinicalNote')}))}>
   <select name="medicationAId" required><option value="">Medication A</option>{catalog.map(m=><option key={String(m.id)} value={String(m.id)}>{String(m.name)} {String(m.strength)}</option>)}</select>
   <select name="medicationBId" required><option value="">Medication B</option>{catalog.map(m=><option key={String(m.id)} value={String(m.id)}>{String(m.name)} {String(m.strength)}</option>)}</select>
   <select name="severity"><option>MODERATE</option><option>MAJOR</option><option>CONTRAINDICATED</option></select>
   <select name="action"><option>BLOCK</option><option>REQUIRE_REVIEW</option></select>
   <input name="clinicalNote" placeholder="Approved clinical interaction rationale" required/>
   <button disabled={busy}>Create interaction draft</button>
  </form>
  {interactionRules.map(r=><article className="list-row" key={String(r.id)}>
   <strong>{String(r.medication_a)} + {String(r.medication_b)} · {String(r.severity)} · {String(r.action)} · {String(r.status)}</strong>
   {r.status==='DRAFT'&&<form className="inline-form" onSubmit={e=>submit(e,'/safety/interaction-rules/'+String(r.id)+'/approve',d=>({note:val(d,'approvalNote')}))}>
    <input name="approvalNote" placeholder="Independent pharmacist approval" required/>
    <button disabled={busy}>Approve interaction rule</button>
   </form>}
  </article>)}
 </section>
 <section className="panel" aria-label="Medication dose limit governance">
  <h3>Medication dose limits</h3>
  <form className="inline-form" onSubmit={e=>submit(e,'/safety/dose-limits',d=>({medicationId:val(d,'medicationId'),doseUnit:val(d,'doseUnit'),maxSingleDose:val(d,'maxSingleDose'),maxDailyDose:val(d,'maxDailyDose'),clinicalNote:val(d,'clinicalNote')}))}>
   {medSelect}<input name="doseUnit" placeholder="Dose unit" required/>
   <input name="maxSingleDose" type="number" min="0.0001" step="0.0001" placeholder="Maximum single dose" required/>
   <input name="maxDailyDose" type="number" min="0.0001" step="0.0001" placeholder="Maximum daily dose" required/>
   <input name="clinicalNote" placeholder="Facility-approved dose rationale" required/>
   <button disabled={busy}>Create dose limit draft</button>
  </form>
  {doseLimits.map(r=><article className="list-row" key={String(r.id)}>
   <strong>{String(r.name)} · max single {String(r.max_single_dose)} {String(r.dose_unit)} · max daily {String(r.max_daily_dose)} · {String(r.status)}</strong>
   <small>{String(r.clinical_note)}</small>
   {r.status==='DRAFT'&&<form className="inline-form" onSubmit={e=>submit(e,'/safety/dose-limits/'+String(r.id)+'/approve',d=>({note:val(d,'approvalNote')}))}>
    <input name="approvalNote" placeholder="Independent pharmacist approval" required/>
    <button disabled={busy}>Approve dose limits</button>
   </form>}
  </article>)}
 </section>
 <section className="panel" aria-label="Facility returned medication policy">
  <h3>Returned medication disposition policy</h3>
  <p>Returns are quarantined by default. Restocking is allowed only under an independently approved facility policy, for sealed unopened stock with the required storage-integrity evidence.</p>
  <form className="inline-form" onSubmit={e=>submit(e,'/safety/return-policies',d=>({allowRestockSealedUnopened:val(d,'allowRestockSealedUnopened')==='on',requireStorageIntegrity:val(d,'requireStorageIntegrity')==='on'}))}>
   <label><input type="checkbox" name="allowRestockSealedUnopened"/> Permit sealed, unopened returns to be restocked</label>
   <label><input type="checkbox" name="requireStorageIntegrity" defaultChecked/> Require storage integrity confirmation</label>
   <button disabled={busy}>Create return policy draft</button>
  </form>
  {returnPolicies.map(policy=><article className="list-row" key={String(policy.id)}>
   <strong>Restock sealed unopened: {String(policy.allow_restock_sealed_unopened)} · Storage integrity required: {String(policy.require_storage_integrity)} · {String(policy.status)}</strong>
   {policy.status==='DRAFT'&&<form className="inline-form" onSubmit={e=>submit(e,'/safety/return-policies/'+String(policy.id)+'/approve',d=>({note:val(d,'returnPolicyApprovalNote')}))}>
    <input name="returnPolicyApprovalNote" placeholder="Independent pharmacist approval note" required/>
    <button disabled={busy}>Approve return policy</button>
   </form>}
   {policy.status==='APPROVED'&&<button type="button" disabled={busy} onClick={()=>void call(base+'/safety/return-policies/'+String(policy.id)+'/retire',{method:'POST'}).then(load).catch(e=>setError(String(e)))}>Retire policy</button>}
  </article>)}
 </section>
 <h3>Patient medication history</h3>
 <form className="inline-form" onSubmit={loadMedicationHistory}>
  <input name="historyPatientId" placeholder="Patient UUID" required/>
  <button disabled={busy}>Load medication history</button>
 </form>
 {history.map(r=><article className="list-row" key={String(r.id)}>
  <strong>{String(r.dispensed_medications??(String(r.name)+' '+String(r.strength)))} · {String(r.status)}</strong>
  <small>Dose {String(r.dose_instruction??'legacy')} · {String(r.route_code??'legacy')} · {String(r.frequency_instruction??'legacy')} · {String(r.duration_instruction??'legacy')}</small>
  <small>Prescribed {String(r.prescribed_at)} · signed by {String(r.signed_by??r.prescribed_by)} · dispensed {String(r.ledger_dispensed_quantity??0)} · administered {String(r.administered_quantity??0)} · returned {String(r.returned_quantity??0)} · {String(r.instructions)}</small>
 </article>)}
 {administrationHistory.length>0&&<section className="list-row" aria-label="Medication administration history">
  <h4>Administration events</h4>
  {administrationHistory.map(a=><small key={String(a.id)}>{String(a.name)} · {String(a.outcome)} · quantity {String(a.administered_quantity)} · route {String(a.route_code??'not given')} · {String(a.administered_at)} · {String(a.reason??'')}</small>)}
 </section>}
 <h3>Prescription review & dispensing</h3>{rx.map(r=><article className="list-row" key={r.id}><strong>{String(r.name)} {String(r.strength)} · {r.status}</strong><small>Patient {String(r.patient_id)} · dispensed {String(r.dispensed_quantity??0)} / {String(r.quantity)} · dose {String(r.dose_instruction??'legacy')}, route {String(r.route_code??'legacy')}, frequency {String(r.frequency_instruction??'legacy')}, duration {String(r.duration_instruction??'legacy')} · {String(r.instructions)}</small>
 {r.status==='APPROVED'&&<form className="inline-form" onSubmit={e=>submit(e,'/prescriptions/'+String(r.id)+'/substitution-requests',d=>({substituteMedicationId:val(d,'substituteMedicationId'),reason:val(d,'substitutionReason'),idempotencyKey:val(d,'substitutionKey')}))}>
  <select name="substituteMedicationId" required><option value="">Choose substitute medication</option>{catalog.filter(m=>m.id!==r.medication_id&&Boolean(m.active)).map(m=><option key={String(m.id)} value={String(m.id)}>{String(m.name)} {String(m.strength)}</option>)}</select>
  <input name="substitutionReason" placeholder="Reason for substitution" required/>
  <input name="substitutionKey" placeholder="Unique request key" required/>
  <button disabled={busy}>Request prescriber approval</button>
 </form>}
 {r.status==='PENDING'&&<form className="inline-form" onSubmit={e=>submit(e,'/prescriptions/'+r.id+'/review',d=>({approve:val(d,'decision')==='APPROVE',note:val(d,'note')}))}><select name="decision"><option>APPROVE</option><option>REJECT</option></select><input name="note" placeholder="Review note" required/><button disabled={busy}>Review</button></form>}
 {(r.status==='PENDING'||r.status==='APPROVED')&&<form className="inline-form" onSubmit={e=>submit(e,'/prescriptions/'+r.id+'/cancel',d=>({reason:val(d,'reason')}))}> <input name="reason" placeholder="Cancellation reason" required/><button disabled={busy}>Cancel unfilled prescription</button></form>}{(r.status==='APPROVED'||r.status==='PARTIALLY_DISPENSED')&&<form className="inline-form" onSubmit={e=>submit(e,'/prescriptions/'+r.id+'/dispense',d=>({lotId:val(d,'lotId'),quantity:val(d,'quantity')||null,idempotencyKey:val(d,'key')}))}>{dispenseLotSelect}<input name="quantity" type="number" min="0.001" step="0.001" placeholder="Quantity (blank = remaining)"/><input name="key" placeholder="Unique request key" required/><button disabled={busy}>Record dispensing</button></form>}</article>)}
 <h3>Substitution approval queue</h3>
 {substitutionRequests.map(s=><article className="list-row" key={String(s.id)}>
  <strong>{String(s.original_name)} {String(s.original_strength)} → {String(s.substitute_name)} {String(s.substitute_strength)} · {String(s.status)}</strong>
  <small>Patient {String(s.patient_id)} · prescription {String(s.prescription_id)} · requested: {String(s.reason)}</small>
  {s.status==='PENDING'&&<form className="inline-form" onSubmit={e=>submit(e,'/substitution-requests/'+String(s.id)+'/decision',d=>({decision:val(d,'decision'),note:val(d,'decisionNote')}))}>
   <select name="decision"><option value="APPROVE">Approve</option><option value="REJECT">Reject</option></select>
   <input name="decisionNote" placeholder="Prescriber decision and clinical rationale" required/>
   <button disabled={busy}>Record prescriber decision</button>
  </form>}
  {s.status==='APPROVED'&&<small>Approved by original prescriber. Dispense only the approved substitute.</small>}
 </article>)}
 <h3>Medication administration record</h3>
 {administrations.map(a=><article className="list-row" key={String(a.dispense_movement_id)}>
  <strong>{String(a.name)} {String(a.strength)} · patient {String(a.patient_id)}</strong>
  <small>Prescription {String(a.prescription_id)} · dispensed {String(a.dispensed_quantity)} · administered {String(a.administered_quantity)} · returned {String(a.returned_quantity)} · remaining {String(a.available_quantity)}</small>
  <small>Signed directions: {String(a.dose_instruction)} · {String(a.route_code)} · {String(a.frequency_instruction)} · {String(a.duration_instruction)} · lot {String(a.lot_number)}</small>
  <form className="inline-form" onSubmit={e=>submit(e,'/dispense-movements/'+String(a.dispense_movement_id)+'/administrations',d=>{
   const outcome=val(d,'outcome');
   return {outcome,quantity:outcome==='ADMINISTERED'?val(d,'quantity'):'0',
    routeCode:outcome==='ADMINISTERED'?val(d,'routeCode'):'',reason:val(d,'reason'),idempotencyKey:val(d,'key')};
  })}>
   <select name="outcome"><option>ADMINISTERED</option><option>NOT_GIVEN</option><option>HELD</option></select>
   <input name="quantity" type="number" min="0.001" step="0.001" placeholder="Administered stock units"/>
   <input name="routeCode" placeholder="Route used" defaultValue={String(a.route_code??'')}/>
   <input name="reason" placeholder="Reason / administration note"/>
   <input name="key" placeholder="Unique administration key" required/>
   <button disabled={busy}>Record administration</button>
  </form>
 </article>)}
 <h3>Stock ledger</h3>{ledger.map(l=><article className="list-row" key={l.id}><p>{String(l.kind)} · {String(l.quantity)} · lot {String(l.lot_id)} · {String(l.reason)}</p>{l.kind==='DISPENSE'&&<form className="inline-form" onSubmit={e=>submit(e,'/dispense-movements/'+l.id+'/returns',d=>({quantity:val(d,'quantity'),reason:val(d,'reason'),confirmedUnadministered:val(d,'confirmedUnadministered')==='on',condition:val(d,'condition'),storageIntegrityConfirmed:val(d,'storageIntegrityConfirmed')==='on',restockRequested:val(d,'restockRequested')==='on',restockApprovalNote:val(d,'restockApprovalNote')||null,idempotencyKey:val(d,'key')}))}><input name="quantity" type="number" min="0.001" step="0.001" placeholder="Return quantity" required/><input name="reason" placeholder="Return reason" required/><input name="key" placeholder="Unique return key" required/><select name="condition"><option>UNKNOWN</option><option>SEALED_UNOPENED</option><option>OPENED</option><option>DAMAGED</option><option>TEMPERATURE_EXPOSED</option></select><label><input name="confirmedUnadministered" type="checkbox" required/> I confirm this quantity was not administered</label><label><input name="storageIntegrityConfirmed" type="checkbox"/> Storage integrity verified</label><label><input name="restockRequested" type="checkbox"/> Request restocking (sealed, unopened only)</label><input name="restockApprovalNote" placeholder="Independent restock approval note if restocking"/><button disabled={busy}>Record return or quarantine</button></form>}</article>)}
 </section>;
}
