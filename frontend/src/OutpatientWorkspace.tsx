import { useCallback,useEffect,useState } from "react";
import type { FormEvent } from "react";
type ApiCall=<T,>(path:string,init?:RequestInit)=>Promise<T>;
type Patient={id:string;medicalRecordNumber:string;givenName:string;familyName:string};
type Item={id:string;display_name:string;service_code:string;category:string;default_price:number;currency:string;billing_policy:string;is_active:boolean;requires_order:boolean;version_number:number};
type Row={id:string;status?:string;[key:string]:unknown};
type Dept={id:string;name:string;status?:string};
type Point={id:string;name:string;status?:string};
export default function OutpatientWorkspace({facilityId,departments,points,call}:{facilityId:string;departments:Dept[];points:Point[];call:ApiCall}){
 const base="/api/v1/facilities/"+facilityId+"/outpatient";
 const [tab,setTab]=useState("reception"),[patientQuery,setPatientQuery]=useState(""),[patients,setPatients]=useState<Patient[]>([]),[patientId,setPatientId]=useState("");
 const [catalog,setCatalog]=useState<Item[]>([]),[appointments,setAppointments]=useState<Row[]>([]),[queue,setQueue]=useState<Row[]>([]);
 const [servicePoint,setServicePoint]=useState(points[0]?.id??""),[encounters,setEncounters]=useState<Row[]>([]),[encounterId,setEncounterId]=useState("");
 const [orders,setOrders]=useState<Row[]>([]),[invoices,setInvoices]=useState<Row[]>([]),[followups,setFollowups]=useState<Row[]>([]),[schedules,setSchedules]=useState<Row[]>([]),[selectedTicket,setSelectedTicket]=useState(''),[policy,setPolicy]=useState<Row|null>(null);
 const [report,setReport]=useState<unknown>(null),[reconciliation,setReconciliation]=useState<unknown>(null),[draftNote,setDraftNote]=useState("");
 const [triageRows,setTriageRows]=useState<Row[]>([]),[triageProtocols,setTriageProtocols]=useState<Row[]>([]),[selectedProtocolId,setSelectedProtocolId]=useState(""),[notes,setNotes]=useState<Row[]>([]),[diagnoses,setDiagnoses]=useState<Row[]>([]),[invoicePayments,setInvoicePayments]=useState<Row[]>([]),[invoiceLines,setInvoiceLines]=useState<Row[]>([]),[selectedInvoiceId,setSelectedInvoiceId]=useState(''),[receipt,setReceipt]=useState<Row|null>(null),[refunds,setRefunds]=useState<Row[]>([]),[selectedPaymentId,setSelectedPaymentId]=useState(''),[refundReceipt,setRefundReceipt]=useState<Row|null>(null),[availableSlots,setAvailableSlots]=useState<Row[]>([]);
 const [busy,setBusy]=useState(false),[error,setError]=useState(""),[message,setMessage]=useState("");
 const load=useCallback(async()=>{
  setBusy(true);setError("");
  try{
   const now=new Date(),from=new Date(now);from.setHours(0,0,0,0);const to=new Date(from);to.setDate(to.getDate()+1);
   const results=await Promise.all([
    call<Item[]>(base+"/catalog"),
    call<Row[]>(base+"/appointments?from="+encodeURIComponent(from.toISOString())+"&to="+encodeURIComponent(to.toISOString())),
    call<Row[]>(base+"/invoices"),call<Row[]>(base+"/follow-ups"),call<Row[]>(base+"/schedules"),call<Row>(base+"/billing-policy")
   ]);
   setCatalog(results[0]);setAppointments(results[1]);setInvoices(results[2]);setFollowups(results[3]);setSchedules(results[4]);setPolicy(results[5]);
   if(servicePoint)setQueue(await call<Row[]>(base+"/queue/"+servicePoint));
  }catch(e){setError(e instanceof Error?e.message:"Unable to load outpatient worklists.");}
  finally{setBusy(false);}
 },[base,call,servicePoint]);
 useEffect(()=>{void load();},[load]);
 async function run(e:FormEvent<HTMLFormElement>,work:(d:FormData)=>Promise<void>){
  e.preventDefault();const form=e.currentTarget;setBusy(true);setError("");setMessage("");
  try{await work(new FormData(form));await load();setMessage("Saved successfully.");}
  catch(x){setError(x instanceof Error?x.message:"The requested outpatient action failed.");}
  finally{setBusy(false);}
 }
 function selectPatient(id:string){setPatientId(id);setSelectedTicket("");setEncounterId("");setDraftNote("");setNotes([]);setDiagnoses([]);setOrders([]);}
 async function searchPatients(e:FormEvent<HTMLFormElement>){
  e.preventDefault();setError("");
  try{const rows=await call<Patient[]>("/api/v1/facilities/"+facilityId+"/patients?query="+encodeURIComponent(patientQuery));setPatients(rows);if(rows.length===1)selectPatient(rows[0].id);}
  catch(x){setError(x instanceof Error?x.message:"Patient search failed.");}
 }
 async function loadEncounters(){const rows=await call<Row[]>(base+"/encounters?patientId="+patientId);setEncounters(rows);if(rows.length)setEncounterId(String(rows[0].id));}
 async function loadOrders(){setOrders(await call<Row[]>(base+"/orders?encounterId="+encounterId));}
 async function loadClinicalRecords(){if(!encounterId)return;const [n,d]=await Promise.all([call<Row[]>(base+"/encounters/"+encounterId+"/notes"),call<Row[]>(base+"/encounters/"+encounterId+"/diagnoses")]);setNotes(n);setDiagnoses(d);}
 async function loadTriage(){setTriageRows(await call<Row[]>(base+"/triage?patientId="+patientId));}
 async function loadTriageProtocols(){
  const rows=await call<Row[]>(base+"/triage/protocols");setTriageProtocols(rows);
  if(!selectedProtocolId){const approved=rows.find(x=>x.status==="APPROVED");if(approved)setSelectedProtocolId(String(approved.id));}
 }
 async function loadInvoicePayments(id:string){setSelectedInvoiceId(id);setInvoicePayments(await call<Row[]>(base+"/invoices/"+id+"/payments"));}
 async function loadInvoiceLines(id:string){setSelectedInvoiceId(id);setInvoiceLines(await call<Row[]>(base+"/invoices/"+id+"/lines"));}
 async function loadPaymentRefunds(id:string){setSelectedPaymentId(id);setRefunds(await call<Row[]>(base+"/payments/"+id+"/refunds"));}
 async function transition(path:string,status:string,reason?:string){
  try{setBusy(true);await call(path,{method:"PATCH",body:JSON.stringify({status,reason})});await load();setMessage("Workflow status updated.");}
  catch(x){setError(x instanceof Error?x.message:"State transition failed.");}finally{setBusy(false);}
 }
 const tabs=[["reception","Reception & queue"],["triage","Triage"],["encounters","Encounters"],["orders","Orders & catalog"],["billing","Billing"],["followup","Follow-up"],["reports","Reports"],["schedules","Schedules"]];
 return <div className="outpatient-workspace">
  <section className="panel">
   <div className="split-heading"><div><p className="eyebrow">Outpatient services</p><h2>Care delivery workspace</h2></div><button className="quiet" onClick={()=>void load()} disabled={busy}>Refresh</button></div>
   <p className="lead">Select a patient before patient-linked workflows. Clinical, reception and financial actions are separately authorized by the API.</p>
   <form className="inline-form" onSubmit={searchPatients}><input value={patientQuery} onChange={e=>setPatientQuery(e.target.value)} minLength={2} placeholder="Search MRN, name, phone or identifier"/><button className="primary" disabled={patientQuery.trim().length<2}>Find patient</button></form>
   {patients.length>0&&<div className="list">{patients.map(p=><div className="list-row" key={p.id}><button className="quiet" onClick={()=>{selectPatient(p.id);setMessage("Selected "+p.medicalRecordNumber);}}><strong>{p.familyName}, {p.givenName}</strong><small>{p.medicalRecordNumber}</small></button><span>{patientId===p.id?"Selected":""}</span></div>)}</div>}
   {patientId&&<p className="notice">Patient selected. Patient ID: {patientId}</p>}
  </section>
  <div className="nav-row">{tabs.map(t=><button key={t[0]} className={tab===t[0]?"nav active":"nav"} onClick={()=>setTab(t[0])}>{t[1]}</button>)}</div>

  {tab==="reception"&&<div className="two-column">
   <section className="panel"><h3>Book appointment</h3><form className="stack" onSubmit={e=>run(e,async d=>{
    if(!patientId)throw new Error("Select a patient first.");
    await call(base+"/appointments",{method:"POST",body:JSON.stringify({patientId:patientId,departmentId:d.get("departmentId"),servicePointId:d.get("servicePointId")||null,scheduleId:d.get("scheduleId")||null,startsAt:new Date(String(d.get("startsAt"))).toISOString(),endsAt:new Date(String(d.get("endsAt"))).toISOString(),reason:d.get("reason")})});
   })}>
    <label>Department<select name="departmentId">{departments.filter(d=>d.status!=="INACTIVE").map(d=><option key={d.id} value={d.id}>{d.name}</option>)}</select></label>
    <label>Service point<select name="servicePointId"><option value="">Unassigned</option>{points.filter(p=>p.status!=="INACTIVE").map(p=><option key={p.id} value={p.id}>{p.name}</option>)}</select></label><label>Schedule (optional, validates provider/resource slot)<select name="scheduleId"><option value="">No specific schedule</option>{schedules.map(s=><option key={String(s.id)} value={String(s.id)}>{String(s.resource_key??s.provider_user_id??s.service_point_id??s.department_id)} · weekday {String(s.weekday)} · {String(s.starts_at)}–{String(s.ends_at)}</option>)}</select></label>
    <label>Start<input name="startsAt" type="datetime-local" required/></label><label>End<input name="endsAt" type="datetime-local" required/></label>
    <label>Reason<input name="reason" maxLength={2000}/></label><button className="primary" disabled={!patientId||busy}>Book appointment</button>
   </form></section>
   <section className="panel"><h3>Walk-in registration</h3><form className="stack" onSubmit={e=>run(e,async d=>{
    if(!patientId)throw new Error("Select a patient first.");
    await call(base+"/walk-ins",{method:"POST",body:JSON.stringify({patientId:patientId,departmentId:d.get("departmentId"),servicePointId:d.get("servicePointId"),reason:d.get("reason")})});
   })}>
    <label>Department<select name="departmentId">{departments.map(d=><option key={d.id} value={d.id}>{d.name}</option>)}</select></label>
    <label>Service point<select name="servicePointId" required>{points.map(p=><option key={p.id} value={p.id}>{p.name}</option>)}</select></label>
    <label>Reason<input name="reason" maxLength={2000}/></label><button className="primary" disabled={!patientId||busy}>Check in walk-in</button>
   </form></section>
   <section className="panel"><h3>Today's appointments</h3><div className="list">{appointments.map(a=><article className="list-row" key={a.id}><strong>{String(a.family_name)}, {String(a.given_name)} · {String(a.appointment_number)}</strong><small>{new Date(String(a.starts_at)).toLocaleString()} · {a.status}</small>
    {a.status==="BOOKED"&&<button className="quiet" onClick={()=>void transition(base+"/appointments/"+a.id,"CONFIRMED")}>Confirm</button>}
    {["BOOKED","CONFIRMED"].includes(String(a.status))&&<div>
     <button className="quiet" disabled={!String(a.service_point_id ?? '')||busy} onClick={()=>void transition(base+"/appointments/"+a.id,"CHECKED_IN")}>Check in</button>
     <button className="quiet" onClick={()=>void transition(base+"/appointments/"+a.id,"CANCELLED","Cancelled by reception")}>Cancel</button>
     <button className="quiet" onClick={()=>void transition(base+"/appointments/"+a.id,"NO_SHOW","Patient did not attend")}>No-show</button>
     <details><summary>Reschedule</summary><form className="stack" onSubmit={e=>run(e,async d=>{await call(base+"/appointments/"+a.id+"/reschedule",{method:"PUT",body:JSON.stringify({departmentId:d.get("departmentId"),servicePointId:d.get("servicePointId")||null,scheduleId:d.get("scheduleId")||null,startsAt:new Date(String(d.get("startsAt"))).toISOString(),endsAt:new Date(String(d.get("endsAt"))).toISOString(),reason:d.get("reason")})});})}>
      <label>Department<select name="departmentId" defaultValue={String(a.department_id)}>{departments.map(d=><option key={d.id} value={d.id}>{d.name}</option>)}</select></label>
      <label>Service point<select name="servicePointId"><option value="">Unassigned</option>{points.map(p=><option key={p.id} value={p.id}>{p.name}</option>)}</select></label>
      <label>Schedule<select name="scheduleId"><option value="">No schedule</option>{schedules.map(s=><option key={String(s.id)} value={String(s.id)}>{String(s.resource_key??s.provider_user_id??s.service_point_id)} · {String(s.weekday)}</option>)}</select></label>
      <label>New start<input name="startsAt" type="datetime-local" required/></label><label>New end<input name="endsAt" type="datetime-local" required/></label>
      <label>Reason<input name="reason" minLength={5} required/></label><button className="primary">Save reschedule</button>
     </form></details>
    </div>}
   </article>)}</div></section>
   <section className="panel"><h3>Service queue</h3><label>Service point<select value={servicePoint} onChange={e=>setServicePoint(e.target.value)}>{points.map(p=><option key={p.id} value={p.id}>{p.name}</option>)}</select></label>
    <div className="list">{queue.map(q=><article className="list-row" key={q.id}><strong>{String(q.ticket_number)} · {String(q.family_name)}, {String(q.given_name)}</strong><small>{String(q.status)} · {String(q.medical_record_number)}</small>
     {q.status==="WAITING"&&<button className="quiet" onClick={()=>void transition(base+"/queue/"+q.id,"CALLED")}>Call</button>}
     {q.status==="CALLED"&&<><button className="quiet" onClick={()=>void transition(base+"/queue/"+q.id,"WAITING")}>Return to waiting</button><button className="quiet" onClick={()=>void transition(base+"/queue/"+q.id,"IN_SERVICE")}>Start service</button></>}
     {q.status==="IN_SERVICE"&&<><button className="quiet" onClick={()=>void transition(base+"/queue/"+q.id,"COMPLETED")}>Complete</button><button className="quiet" onClick={()=>{selectPatient(String(q.patient_id));setSelectedTicket(String(q.id));setTab("triage");}}>Clinical work</button></>}
     {["WAITING","CALLED","IN_SERVICE"].includes(String(q.status))&&<details><summary>Cancel / mark left</summary><form className="stack" onSubmit={e=>run(e,async d=>{await call(base+"/queue/"+q.id,{method:"PATCH",body:JSON.stringify({status:d.get("status"),reason:d.get("reason")})});})}><label>Action<select name="status"><option>CANCELLED</option><option>LEFT</option></select></label><label>Reason<input name="reason" minLength={5} required/></label><button className="quiet">Confirm queue change</button></form></details>}
    </article>)}</div>
   </section>
  </div>}

  {tab==="triage"&&<section className="panel"><h3>Triage observations and handoff</h3><p className="lead">Acuity and thresholds are governed by an independently approved facility protocol. MedHub records observations and handoffs; it does not independently score or make clinical decisions.</p>
   <div className="split-heading"><button className="quiet" disabled={!patientId} onClick={()=>void loadTriage().catch(e=>setError(e instanceof Error?e.message:"Triage history could not be loaded."))}>Load patient triage history</button><button className="quiet" onClick={()=>void loadTriageProtocols().catch(e=>setError(e instanceof Error?e.message:"Triage protocols could not be loaded."))}>Load facility protocols</button></div>
   <div className="list">{triageProtocols.map(protocol=><article className="list-row" key={String(protocol.id)}><strong>{String(protocol.display_name)} · {String(protocol.protocol_code)} v{String(protocol.protocol_version)}</strong><small>{String(protocol.status)} · acuity: {String(protocol.acuity_codes)}</small>{protocol.status==="DRAFT"&&<button className="quiet" onClick={async()=>{try{await call(base+"/triage/protocols/"+protocol.id+"/approve",{method:"POST"});await loadTriageProtocols();setMessage("Protocol approved by a separate clinical governance user.");}catch(e){setError(e instanceof Error?e.message:"Protocol approval failed.");}}}>Approve draft</button>}{protocol.status==="APPROVED"&&<form className="inline-form" onSubmit={e=>run(e,async d=>{await call(base+"/triage/protocols/"+protocol.id+"/retire",{method:"POST",body:JSON.stringify({reason:d.get("reason")})});await loadTriageProtocols();})}><input name="reason" placeholder="Retirement reason" minLength={5} required/><button className="quiet">Retire</button></form>}</article>)}</div>
   <details><summary>Draft a facility triage protocol (clinical governance)</summary><form className="stack" onSubmit={e=>run(e,async d=>{const codes=String(d.get("acuityCodes")||"").split(",").map(x=>x.trim()).filter(Boolean);await call(base+"/triage/protocols",{method:"POST",body:JSON.stringify({protocolCode:d.get("protocolCode"),protocolVersion:d.get("protocolVersion"),displayName:d.get("displayName"),acuityCodes:codes,effectiveFrom:d.get("effectiveFrom"),effectiveUntil:d.get("effectiveUntil")||null,changeReason:d.get("changeReason")})});await loadTriageProtocols();})}><label>Protocol code<input name="protocolCode" required maxLength={60}/></label><label>Version<input name="protocolVersion" required maxLength={40}/></label><label>Display name<input name="displayName" required maxLength={180}/></label><label>Allowed acuity codes (comma-separated)<input name="acuityCodes" required placeholder="RED, ORANGE, YELLOW, GREEN"/></label><label>Effective from<input name="effectiveFrom" type="date" required/></label><label>Effective until<input name="effectiveUntil" type="date"/></label><label>Clinical governance reason<textarea name="changeReason" minLength={5} required/></label><button className="primary">Save protocol draft</button></form></details>
   {triageRows.map(t=><article className="list-row" key={String(t.id)}><strong>{String(t.observed_at)} · {String(t.acuity_code??"Acuity not recorded")}</strong><small>Temp {String(t.temperature_c??"n/a")} °C · BP {String(t.systolic_bp??"n/a")}/{String(t.diastolic_bp??"n/a")} · Pulse {String(t.pulse_bpm??"n/a")} · SpO₂ {String(t.oxygen_saturation??"n/a")}%</small>{Boolean(t.escalation_reason)&&<p>Escalation: {String(t.escalation_reason)}</p>}
    {Boolean(t.handoff_to)&&<p>Handoff: {t.handoff_acknowledged_at?"Acknowledged":"Awaiting acknowledgement"}</p>}
    {Boolean(t.handoff_to)&&!t.handoff_acknowledged_at&&<button className="quiet" onClick={async()=>{try{await call(base+"/triage/"+t.id+"/acknowledge",{method:"POST"});await loadTriage();setMessage("Handoff acknowledged.");}catch(e){setError(e instanceof Error?e.message:"Handoff acknowledgement failed.");}}}>Acknowledge handoff</button>}</article>)}
   <form className="stack" onSubmit={e=>run(e,async d=>{
    if(!patientId)throw new Error("Select a patient first.");
    const protocol=triageProtocols.find(x=>String(x.id)===String(d.get("protocolId")));
    if(!protocol||protocol.status!=="APPROVED")throw new Error("Select an approved facility triage protocol.");
    await call(base+"/triage",{method:"POST",body:JSON.stringify({patientId:patientId,queueTicketId:d.get("queueTicketId")||selectedTicket||null,temperatureC:d.get("temperatureC")||null,systolicBp:d.get("systolicBp")||null,diastolicBp:d.get("diastolicBp")||null,pulseBpm:d.get("pulseBpm")||null,respiratoryRate:d.get("respiratoryRate")||null,oxygenSaturation:d.get("oxygenSaturation")||null,weightKg:d.get("weightKg")||null,heightCm:d.get("heightCm")||null,painScore:d.get("painScore")||null,acuityCode:d.get("acuityCode")||null,protocolCode:protocol.protocol_code,protocolVersion:protocol.protocol_version,escalationReason:d.get("escalationReason")||null,handoffTo:d.get("handoffTo")||null,notes:d.get("notes")||null})});
   })}>
    <label>Queue ticket UUID (optional)<input name="queueTicketId" defaultValue={selectedTicket} placeholder="Selected queue ticket UUID"/></label>
    <div className="two-column"><label>Temperature °C<input name="temperatureC" type="number" min="25" max="45" step="0.1"/></label><label>Systolic BP<input name="systolicBp" type="number" min="40" max="300"/></label><label>Diastolic BP<input name="diastolicBp" type="number" min="20" max="200"/></label><label>Pulse / min<input name="pulseBpm" type="number" min="20" max="250"/></label><label>Respiratory rate<input name="respiratoryRate" type="number" min="4" max="80"/></label><label>Oxygen saturation %<input name="oxygenSaturation" type="number" min="0" max="100" step="0.01"/></label><label>Weight kg<input name="weightKg" type="number" min="0.2" max="500" step="0.01"/></label><label>Height cm<input name="heightCm" type="number" min="20" max="260" step="0.01"/></label><label>Pain score 0–10<input name="painScore" type="number" min="0" max="10"/></label><label>Approved facility protocol<select name="protocolId" value={selectedProtocolId} onChange={e=>setSelectedProtocolId(e.target.value)} required><option value="">Select approved protocol</option>{triageProtocols.filter(p=>p.status==="APPROVED").map(p=><option key={String(p.id)} value={String(p.id)}>{String(p.display_name)} · {String(p.protocol_code)} v{String(p.protocol_version)}</option>)}</select></label><label>Clinician-assigned acuity code<select name="acuityCode" required><option value="">Select governed code</option>{(()=>{const p=triageProtocols.find(x=>String(x.id)===selectedProtocolId);try{return (JSON.parse(String(p?.acuity_codes??"[]")) as string[]).map(code=><option key={code} value={code}>{code}</option>);}catch{return [];}})()}</select></label></div>
    <label>Escalation reason (requires triage.escalate)<textarea name="escalationReason"/></label><label>Handoff recipient user UUID<input name="handoffTo"/></label><label>Notes<textarea name="notes"/></label>
    <button className="primary" disabled={!patientId||busy}>Save observations / handoff</button>
   </form>
  </section>}

  {tab==="encounters"&&<div className="two-column">
   <section className="panel"><h3>Encounter lifecycle</h3><button className="quiet" disabled={!patientId} onClick={()=>void loadEncounters()}>Load patient encounters</button>
    <form className="stack" onSubmit={e=>run(e,async d=>{if(!patientId)throw new Error("Select a patient first.");const x=await call<Row>(base+"/encounters",{method:"POST",body:JSON.stringify({patientId:patientId,queueTicketId:d.get("queueTicketId")||null,encounterType:d.get("encounterType")})});setEncounterId(String(x.id));await loadEncounters();})}>
     <label>Queue ticket UUID (must be IN_SERVICE)<input name="queueTicketId" defaultValue={selectedTicket}/></label><label>Encounter type<select name="encounterType"><option>OUTPATIENT</option><option>EMERGENCY</option><option>FOLLOW_UP</option></select></label><button className="primary" disabled={!patientId}>Open encounter</button>
    </form>
    <div className="list">{encounters.map(x=><button className="list-row quiet" key={x.id} onClick={()=>setEncounterId(String(x.id))}><strong>{String(x.encounter_number)}</strong><small>{String(x.encounter_type)} · {String(x.status)}</small></button>)}</div>
    {encounterId&&<div className="stack"><p>Selected encounter: {encounterId}</p><button className="quiet" onClick={()=>void transition(base+"/encounters/"+encounterId,"IN_PROGRESS")}>Mark in progress</button><button className="quiet" onClick={()=>void loadClinicalRecords()}>Load signed notes and diagnoses</button>
     <form className="stack" onSubmit={e=>run(e,async d=>{const note=await call<Row>(base+"/encounters/"+encounterId+"/notes",{method:"POST",body:JSON.stringify({noteType:d.get("noteType"),content:d.get("content")})});setDraftNote(String(note.id));setMessage("Draft note saved. Review before signing.");})}>
      <label>Note type<select name="noteType"><option>HISTORY</option><option>EXAMINATION</option><option>ASSESSMENT</option><option>PLAN</option><option>PROGRESS</option><option>DISCHARGE</option></select></label><label>Clinical note<textarea name="content" required maxLength={50000}/></label><button className="primary">Save draft</button>
     </form>
     {draftNote&&<button className="primary" onClick={async()=>{try{await call(base+"/encounters/"+encounterId+"/notes/"+draftNote+"/sign",{method:"POST"});setDraftNote("");setMessage("Clinical note signed and immutable.");}catch(x){setError(String(x));}}}>Sign draft note</button>}
     {notes.length>0&&<section className="panel"><h4>Clinical note history</h4><div className="list">{notes.map(n=><article className="list-row" key={String(n.id)}><strong>{String(n.note_type)} · v{String(n.version_number)} · {String(n.status)}</strong><small>{String(n.created_at)} {n.amends_note_id? " · amends "+String(n.amends_note_id):""}</small><p>{String(n.content)}</p></article>)}</div>
      <form className="stack" onSubmit={e=>run(e,async d=>{const created=await call<Row>(base+"/encounters/"+encounterId+"/notes",{method:"POST",body:JSON.stringify({noteType:d.get("noteType"),content:d.get("content"),amendsNoteId:d.get("amendsNoteId"),amendmentReason:d.get("amendmentReason")})});setDraftNote(String(created.id));await loadClinicalRecords();})}>
       <h4>Amend signed note</h4><label>Signed note<select name="amendsNoteId" required>{notes.filter(n=>n.status==="SIGNED"||n.status==="AMENDED").map(n=><option key={String(n.id)} value={String(n.id)}>{String(n.note_type)} v{String(n.version_number)}</option>)}</select></label><label>Amendment note type<input name="noteType" defaultValue="PROGRESS" required/></label><label>Amendment reason<textarea name="amendmentReason" minLength={5} required/></label><label>Corrective content<textarea name="content" required maxLength={50000}/></label><button className="primary">Create amendment draft</button>
      </form>
     </section>}
     {diagnoses.length>0&&<section className="panel"><h4>Encounter diagnoses</h4><div className="list">{diagnoses.map(d=><div className="list-row" key={String(d.id)}><strong>{String(d.code_system)} {String(d.code)} · {String(d.display_text)}</strong><small>{String(d.diagnosis_type)} · {String(d.clinical_status)}</small></div>)}</div></section>}
     <form className="stack" onSubmit={e=>run(e,async d=>{await call(base+"/encounters/"+encounterId+"/diagnoses",{method:"POST",body:JSON.stringify({codeSystem:d.get("codeSystem"),code:d.get("code"),displayText:d.get("displayText"),diagnosisType:d.get("diagnosisType")})});})}>
      <label>Code system<input name="codeSystem" placeholder="ICD-10 / ICD-11 / ICPC-2" required/></label><label>Code<input name="code" required/></label><label>Display text<input name="displayText" required/></label><label>Type<select name="diagnosisType"><option>PRIMARY</option><option>SECONDARY</option><option>DIFFERENTIAL</option></select></label><button className="primary">Record diagnosis</button>
     </form><button className="quiet" onClick={()=>void transition(base+"/encounters/"+encounterId,"COMPLETED")}>Complete encounter</button>
    </div>}
   </section>
  </div>}

  {tab==="orders"&&<div className="two-column">
   <section className="panel"><h3>Service catalog</h3><div className="list">{catalog.map(s=><article className="list-row" key={s.id}><strong>{s.display_name}</strong><small>{s.service_code} · v{s.version_number} · {s.category} · {s.currency} {Number(s.default_price).toLocaleString()} · {s.billing_policy} · {s.requires_order?"Order required":"Direct service"} · {s.is_active?"ACTIVE":"INACTIVE"}</small>
     <details><summary>{s.is_active?"Deactivate":"Activate"}</summary><form className="stack" onSubmit={e=>run(e,async d=>{await call(base+"/catalog/"+s.id+"/status",{method:"PATCH",body:JSON.stringify({status:s.is_active?"INACTIVE":"ACTIVE",reason:d.get("reason")})});})}><label>Reason<input name="reason" minLength={5} required/></label><button className="quiet">Confirm status change</button></form></details>
     <details><summary>Edit tariff/service</summary><form className="stack" onSubmit={e=>run(e,async d=>{await call(base+"/catalog/"+s.id,{method:"PATCH",body:JSON.stringify({serviceCode:d.get("serviceCode"),displayName:d.get("displayName"),category:d.get("category"),defaultPrice:Number(d.get("defaultPrice")),currency:s.currency,billingPolicy:d.get("billingPolicy"),departmentId:d.get("departmentId")||null,requiresOrder:d.get("requiresOrder")==="on",changeReason:d.get("changeReason")})});})}>
      <label>Code<input name="serviceCode" defaultValue={s.service_code} required/></label><label>Name<input name="displayName" defaultValue={s.display_name} required/></label>
      <label>Category<select name="category" defaultValue={s.category}><option>CONSULTATION</option><option>PROCEDURE</option><option>LABORATORY</option><option>IMAGING</option><option>OTHER</option></select></label>
      <label>Price<input name="defaultPrice" type="number" min="0" step="0.01" defaultValue={Number(s.default_price)} required/></label>
      <label>Billing policy<select name="billingPolicy" defaultValue={s.billing_policy}><option>PREPAID</option><option>POSTPAID</option></select></label>
      <label>Department<select name="departmentId"><option value="">None</option>{departments.map(d=><option key={d.id} value={d.id}>{d.name}</option>)}</select></label>
      <label><input name="requiresOrder" type="checkbox" defaultChecked={s.requires_order}/> Require a clinical order</label><label>Change reason<input name="changeReason" minLength={5} required placeholder="Why is the tariff/service being changed?"/></label>
      <button className="primary">Save service</button>
     </form></details>
    </article>)}</div>
    <form className="stack" onSubmit={e=>run(e,async d=>{await call(base+"/catalog",{method:"POST",body:JSON.stringify({serviceCode:d.get("serviceCode"),displayName:d.get("displayName"),category:d.get("category"),defaultPrice:Number(d.get("defaultPrice")),currency:"RWF",billingPolicy:d.get("billingPolicy"),departmentId:d.get("departmentId")||null,requiresOrder:d.get("requiresOrder")==="on"})});})}>
     <h4>Add service (catalog.manage)</h4><label>Code<input name="serviceCode" required/></label><label>Name<input name="displayName" required/></label><label>Category<select name="category"><option>CONSULTATION</option><option>PROCEDURE</option><option>LABORATORY</option><option>IMAGING</option><option>OTHER</option></select></label><label>Price RWF<input name="defaultPrice" type="number" min="0" step="0.01" required/></label><label>Billing policy<select name="billingPolicy" defaultValue={String(policy?.default_policy??"PREPAID")}><option>PREPAID</option><option>POSTPAID</option></select></label><label>Department<select name="departmentId"><option value="">None</option>{departments.map(d=><option key={d.id} value={d.id}>{d.name}</option>)}</select></label><label><input name="requiresOrder" type="checkbox" defaultChecked/> Require a clinical order</label><button className="primary">Add catalog service</button>
    </form>
   </section>
   <section className="panel"><h3>Clinical orders</h3><label>Encounter UUID<input value={encounterId} onChange={e=>setEncounterId(e.target.value)}/></label><button className="quiet" onClick={()=>void loadOrders()} disabled={!encounterId}>Load orders</button>
    <form className="stack" onSubmit={e=>run(e,async d=>{if(!encounterId)throw new Error("Select an encounter.");await call(base+"/encounters/"+encounterId+"/orders",{method:"POST",body:JSON.stringify({serviceId:d.get("serviceId"),priorityCode:d.get("priorityCode"),clinicalIndication:d.get("clinicalIndication")})});await loadOrders();})}>
     <label>Service<select name="serviceId">{catalog.map(s=><option key={s.id} value={s.id}>{s.display_name}</option>)}</select></label><label>Priority<select name="priorityCode"><option>ROUTINE</option><option>URGENT</option><option>STAT</option></select></label><label>Clinical indication<textarea name="clinicalIndication"/></label><button className="primary" disabled={!encounterId||!catalog.length}>Request order</button>
    </form>
    <div className="list">{orders.map(o=><article className="list-row" key={o.id}><strong>{String(o.display_name)} · {String(o.order_number)}</strong><small>{o.status}</small>
     {o.status==="REQUESTED"&&<button className="quiet" onClick={()=>void transition(base+"/orders/"+o.id,"AUTHORIZED")}>Authorize</button>}
     {["AUTHORIZED","SCHEDULED"].includes(String(o.status))&&<button className="quiet" onClick={()=>void transition(base+"/orders/"+o.id,"IN_PROGRESS")}>Start (prepaid gate applies)</button>}
     {o.status==="IN_PROGRESS"&&<button className="quiet" onClick={()=>void transition(base+"/orders/"+o.id,"COMPLETED")}>Complete</button>}
    </article>)}</div>
   </section>
  </div>}

  {tab==="billing"&&<div className="two-column">
   <section className="panel"><h3>Facility billing policy</h3><form className="stack" onSubmit={e=>run(e,async d=>{await call(base+"/billing-policy",{method:"PUT",body:JSON.stringify({defaultPolicy:d.get("defaultPolicy"),allowPostpaidOverride:d.get("allowPostpaidOverride")==="on",requirePaymentBeforeService:d.get("requirePaymentBeforeService")==="on",currency:"RWF"})});})}>
    <label>Default policy<select key={String(policy?.default_policy??"PREPAID")} name="defaultPolicy" defaultValue={String(policy?.default_policy??"PREPAID")}><option>PREPAID</option><option>POSTPAID</option></select></label><label><input key={String(policy?.allow_postpaid_override??false)} name="allowPostpaidOverride" type="checkbox" defaultChecked={Boolean(policy?.allow_postpaid_override)}/> Allow authorized overrides</label><label><input key={String(policy?.require_payment_before_service??true)} name="requirePaymentBeforeService" type="checkbox" defaultChecked={policy?.require_payment_before_service===undefined?true:Boolean(policy.require_payment_before_service)}/> Require full payment before prepaid service</label><button className="primary">Save policy</button>
   </form>
   <h3>Create invoice</h3><form className="stack" onSubmit={e=>run(e,async d=>{if(!patientId)throw new Error("Select a patient.");const inv=await call<Row>(base+"/invoices",{method:"POST",body:JSON.stringify({patientId:patientId,encounterId:encounterId||null,billingPolicy:d.get("billingPolicy")||null,lines:[{serviceId:d.get("serviceId"),orderId:d.get("orderId")||null,quantity:Number(d.get("quantity")||1)}]})});await call(base+"/invoices/"+inv.id+"/issue",{method:"POST"});})}>
    <label>Service<select name="serviceId">{catalog.map(s=><option key={s.id} value={s.id}>{s.display_name} · {s.default_price} {s.currency}</option>)}</select></label><label>Linked clinical order<select name="orderId"><option value="">No order (only for services that allow direct billing)</option>{orders.map(o=><option key={String(o.id)} value={String(o.id)}>{String(o.order_number)} · {String(o.display_name)} · {String(o.status)}</option>)}</select></label><label>Quantity<input name="quantity" type="number" min="0.001" step="0.001" defaultValue="1"/></label><label>Policy override<select name="billingPolicy"><option value="">Configured policy</option><option>PREPAID</option><option>POSTPAID</option></select></label><button className="primary" disabled={!patientId||!catalog.length}>Create and issue invoice</button>
   </form></section>
   <section className="panel"><h3>Invoices and manual payments</h3><button className="quiet" disabled={!encounterId} onClick={()=>void loadOrders()}>Load orders for selected encounter</button><div className="list">{invoices.map(i=><article className="list-row" key={i.id}><strong>{String(i.invoice_number)} · {String(i.status)}</strong><small>{String(i.billing_policy)} · {String(i.currency)} {Number(i.total).toLocaleString()} · paid {Number(i.amount_paid).toLocaleString()}</small>
    <button className="quiet" onClick={()=>void loadInvoiceLines(String(i.id))}>Invoice lines</button><button className="quiet" onClick={()=>void loadInvoicePayments(String(i.id))}>Payment history</button>
    {["DRAFT","ISSUED"].includes(String(i.status))&&Number(i.amount_paid)===0&&<details><summary>Void invoice</summary><form className="stack" onSubmit={e=>run(e,async d=>{await call(base+"/invoices/"+i.id+"/void",{method:"POST",body:JSON.stringify({reason:d.get("reason")})});})}><label>Void reason<input name="reason" minLength={5} required/></label><button className="quiet">Confirm invoice void</button></form></details>}
    {selectedInvoiceId===String(i.id)&&invoiceLines.length>0&&<div className="list">{invoiceLines.map(line=><article className="list-row" key={String(line.id)}><strong>{String(line.description)} · v{String(line.version_number??"legacy")}</strong><small>Qty {String(line.quantity)} · {String(line.unit_price)} × {String(line.quantity)} = {String(line.line_total)} {String(i.currency)}</small>{Boolean(line.price_override_reason)&&<small>Price override: {String(line.price_override_reason)}</small>}</article>)}</div>}
    {["ISSUED","PARTIALLY_PAID"].includes(String(i.status))&&<form className="stack" onSubmit={e=>run(e,async d=>{const pay=await call<Row>(base+"/invoices/"+i.id+"/payments",{method:"POST",body:JSON.stringify({amount:Number(d.get("amount")),currency:i.currency,method:d.get("method"),externalReference:d.get("reference")||null,idempotencyKey:crypto.randomUUID()})});setMessage("Payment "+pay.paymentNumber+" captured. Receipt "+pay.receiptNumber);})}>
     <label>Amount<input name="amount" type="number" min="0.01" max={Number(i.total)-Number(i.amount_paid)} step="0.01" required/></label><label>Method<select name="method"><option>CASH</option><option>BANK_TRANSFER</option><option>CARD</option><option>MOBILE_MONEY</option><option>OTHER</option></select></label><label>External reference<input name="reference"/></label><button className="primary">Capture payment</button>
    </form>}
   </article>)}</div>
   {invoicePayments.map(p=><article className="list-row" key={String(p.id)}><strong>{String(p.payment_number)} · {String(p.status)}</strong><small>{String(p.currency)} {String(p.amount)} · {String(p.method)} · {String(p.receipt_number??"No receipt")}</small><button className="quiet" onClick={async()=>{try{setReceipt(await call<Row>(base+"/payments/"+p.id+"/receipt"));}catch(e){setError(String(e));}}}>View receipt</button>
     {p.status==="POSTED"&&<form className="stack" onSubmit={e=>run(e,async d=>{const r=await call<Row>(base+"/payments/"+p.id+"/refunds",{method:"POST",body:JSON.stringify({amount:Number(d.get("amount")),currency:p.currency,reason:d.get("reason"),externalReference:d.get("externalReference")||null,idempotencyKey:crypto.randomUUID()})});setMessage("Refund "+String(r.refundNumber)+" recorded. Refund receipt "+String(r.receiptNumber));await loadPaymentRefunds(String(p.id));})}>
      <label>Refund amount<input name="amount" type="number" min="0.01" max={Math.max(0,Number(p.amount)-Number(p.refunded_amount??0))} step="0.01" required/></label><label>Reason<textarea name="reason" minLength={5} required/></label><label>External refund reference<input name="externalReference" maxLength={160}/></label><button className="quiet">Record partial/full refund</button>
     </form>}
     <button className="quiet" onClick={()=>void loadPaymentRefunds(String(p.id))}>Refund history</button>
     {p.status==="POSTED"&&<form className="stack" onSubmit={e=>run(e,async d=>{await call(base+"/payments/"+p.id+"/reverse",{method:"POST",body:JSON.stringify({status:d.get("status"),reason:d.get("reason")})});await loadInvoicePayments(selectedInvoiceId);})}>
      <label>Reversal type<select name="status"><option>REVERSED</option></select></label><label>Reason<textarea name="reason" required minLength={5}/></label><button className="quiet">Reverse / refund payment</button>
     </form>}</article>)}
   {refunds.length>0&&<section className="panel"><h4>Refund history · {selectedPaymentId}</h4>{refunds.map(r=><article className="list-row" key={String(r.id)}><strong>{String(r.refund_number)} · {String(r.currency)} {String(r.amount)}</strong><small>{String(r.reason)} · {String(r.refunded_at)} · {String(r.receipt_number)}</small><button className="quiet" onClick={async()=>{try{setRefundReceipt(await call<Row>(base+"/refunds/"+r.id+"/receipt"));}catch(e){setError(String(e));}}}>View refund receipt</button></article>)}</section>}
   {refundReceipt&&<section className="panel receipt-print"><div className="split-heading"><h4>Refund receipt {String(refundReceipt.receipt_number)}</h4><button className="quiet" onClick={()=>window.print()}>Print refund receipt</button></div><p>Original payment: {String(refundReceipt.payment_number)}</p><p>Refund: {String(refundReceipt.refund_number)}</p><p>Amount: {String(refundReceipt.currency)} {String(refundReceipt.amount)}</p><p>Reason: {String(refundReceipt.reason)}</p><pre>{JSON.stringify(refundReceipt.receipt_snapshot,null,2)}</pre></section>}
   {receipt&&<section className="panel receipt-print"><div className="split-heading"><div><p className="eyebrow">Payment receipt</p><h4>{String(receipt.receipt_number??"Receipt")}</h4></div><button className="quiet" onClick={()=>window.print()}>Print receipt</button></div>
    <p><strong>Invoice:</strong> {String(receipt.invoice_number)}</p><p><strong>Payment:</strong> {String(receipt.payment_number)}</p>
    <p><strong>Amount:</strong> {String(receipt.currency)} {String(receipt.amount)}</p><p><strong>Method:</strong> {String(receipt.method)}</p>
    <p><strong>Status:</strong> {String(receipt.status)}</p><p><strong>Issued:</strong> {String(receipt.issued_at)}</p>
    <small>Immutable receipt snapshot</small><pre>{JSON.stringify(receipt.receipt_snapshot,null,2)}</pre></section>}
  </section></div>}

  {tab==="followup"&&<div className="two-column"><section className="panel"><h3>Create follow-up</h3><form className="stack" onSubmit={e=>run(e,async d=>{if(!patientId)throw new Error("Select a patient.");await call(base+"/follow-ups",{method:"POST",body:JSON.stringify({patientId:patientId,encounterId:encounterId||null,dueAt:new Date(String(d.get("dueAt"))).toISOString(),taskType:d.get("taskType"),instructions:d.get("instructions")})});})}>
   <label>Due date/time<input name="dueAt" type="datetime-local" required/></label><label>Task type<input name="taskType" required/></label><label>Instructions<textarea name="instructions" required/></label><button className="primary" disabled={!patientId}>Create follow-up</button>
  </form></section><section className="panel"><h3>Follow-up worklist</h3><div className="list">{followups.map(f=><article className="list-row" key={f.id}><strong>{String(f.family_name)}, {String(f.given_name)} · {String(f.task_type)}</strong><small>{String(f.medical_record_number)} · {new Date(String(f.due_at)).toLocaleString()} · {String(f.status)}</small>{["OPEN","OVERDUE"].includes(String(f.status))&&<button className="quiet" onClick={()=>void transition(base+"/follow-ups/"+f.id,"COMPLETED","Completed by facility staff")}>Complete</button>}</article>)}</div></section></div>}

  {tab==="reports"&&<div className="two-column"><section className="panel"><h3>Operational metrics</h3><button className="primary" onClick={async()=>{try{const to=new Date(),from=new Date(to);from.setDate(from.getDate()-7);setReport(await call(base+"/reports/operational?from="+encodeURIComponent(from.toISOString())+"&to="+encodeURIComponent(to.toISOString())));}catch(e){setError(String(e));}}}>Load last 7 days</button>{report!==null&&<pre>{JSON.stringify(report,null,2)}</pre>}</section><section className="panel"><h3>Payment reconciliation</h3><button className="primary" onClick={async()=>{try{const to=new Date(),from=new Date(to);from.setDate(from.getDate()-30);setReconciliation(await call(base+"/reconciliation?from="+encodeURIComponent(from.toISOString())+"&to="+encodeURIComponent(to.toISOString())));}catch(e){setError(String(e));}}}>Reconcile last 30 days</button>{reconciliation!==null&&<pre>{JSON.stringify(reconciliation,null,2)}</pre>}</section></div>}

  {tab==="schedules"&&<section className="panel"><h3>Available slots</h3><form className="stack" onSubmit={e=>run(e,async d=>{const slots=await call<Row[]>(base+"/availability?scheduleId="+encodeURIComponent(String(d.get("scheduleId")))+"&date="+encodeURIComponent(String(d.get("date"))));setAvailableSlots(slots);})}>
   <label>Schedule<select name="scheduleId" required>{schedules.map(s=><option key={String(s.id)} value={String(s.id)}>{String(s.resource_key??s.provider_user_id??s.service_point_id??s.department_id)} · {String(s.weekday)}</option>)}</select></label>
   <label>Date<input name="date" type="date" required/></label><button className="primary" disabled={!schedules.length}>Check availability</button>
  </form>
  <div className="list">{availableSlots.map((slot,i)=><div className="list-row" key={i}><strong>{new Date(String(slot.startsAt)).toLocaleTimeString()}–{new Date(String(slot.endsAt)).toLocaleTimeString()}</strong><small>{slot.available?"Available":"Full"} · remaining capacity {String(slot.remainingCapacity)}</small></div>)}</div>
  <h3>Provider/resource schedule</h3><form className="stack" onSubmit={e=>run(e,async d=>{await call(base+"/schedules",{method:"POST",body:JSON.stringify({departmentId:d.get("departmentId"),servicePointId:d.get("servicePointId")||null,providerUserId:d.get("providerUserId")||null,resourceKey:d.get("resourceKey")||null,weekday:Number(d.get("weekday")),startsAt:d.get("startsAt"),endsAt:d.get("endsAt"),slotMinutes:Number(d.get("slotMinutes")),effectiveFrom:d.get("effectiveFrom"),effectiveUntil:d.get("effectiveUntil")||null,timezone:"Africa/Kigali",bookingPolicy:d.get("bookingPolicy"),maxConcurrent:Number(d.get("maxConcurrent")||1)})});})}>
   <label>Department<select name="departmentId">{departments.map(d=><option key={d.id} value={d.id}>{d.name}</option>)}</select></label><label>Service point<select name="servicePointId"><option value="">Any</option>{points.map(p=><option key={p.id} value={p.id}>{p.name}</option>)}</select></label><label>Provider user UUID<input name="providerUserId"/></label><label>Resource key<input name="resourceKey"/></label><label>Weekday<select name="weekday">{["Sunday","Monday","Tuesday","Wednesday","Thursday","Friday","Saturday"].map((d,i)=><option key={d} value={i}>{d}</option>)}</select></label><label>Starts<input name="startsAt" type="time" required/></label><label>Ends<input name="endsAt" type="time" required/></label><label>Slot minutes<input name="slotMinutes" type="number" min="5" max="480" defaultValue="15"/></label><label>Effective from<input name="effectiveFrom" type="date" required/></label><label>Effective until<input name="effectiveUntil" type="date"/></label>
   <label>Booking policy<select name="bookingPolicy"><option>EXCLUSIVE</option><option>CAPACITY</option></select></label>
   <label>Maximum concurrent bookings<input name="maxConcurrent" type="number" min="1" max="20" defaultValue="1"/></label>
   <button className="primary">Create schedule</button>
  </form></section>}
  {message&&<p className="notice" role="status">{message}</p>}{error&&<p className="error" role="alert">{error}</p>}
 </div>;
}