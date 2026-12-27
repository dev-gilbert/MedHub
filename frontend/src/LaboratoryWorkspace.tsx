import {useCallback,useEffect,useState} from 'react';
import type {FormEvent} from 'react';
type Call=<T,>(path:string,init?:RequestInit)=>Promise<T>;
type Row={id:string;status?:string;[key:string]:unknown};
export default function LaboratoryWorkspace({facilityId,call}:{facilityId:string;call:Call}){
 const base='/api/v1/facilities/'+facilityId+'/laboratory';
 const [rows,setRows]=useState<Row[]>([]),[selected,setSelected]=useState(''),[results,setResults]=useState<Row[]>([]),[criticalNotifications,setCriticalNotifications]=useState<Row[]>([]),[escalations,setEscalations]=useState<Row[]>([]),[analyzerMessages,setAnalyzerMessages]=useState<Row[]>([]),[panels,setPanels]=useState<Row[]>([]),[metrics,setMetrics]=useState<Record<string,unknown>|null>(null),[catalog,setCatalog]=useState<Row[]>([]),[catalogServices,setCatalogServices]=useState<Row[]>([]);
 const [error,setError]=useState(''),[busy,setBusy]=useState(false),[notice,setNotice]=useState(''),[intervals,setIntervals]=useState<Record<string,Row[]>>({}),[selectedIntervalVersion,setSelectedIntervalVersion]=useState(''),[unitConversions,setUnitConversions]=useState<Record<string,Row[]>>({}),[selectedConversionVersion,setSelectedConversionVersion]=useState('');
 const load=useCallback(async()=>{try{const [worklist,stats,critical,versions,services,escalated,analyzer,panelRows]=await Promise.all([call<Row[]>(base+'/worklist'),call<Record<string,unknown>>(base+'/metrics/turnaround'),call<Row[]>(base+'/critical-notifications'),call<Row[]>(base+'/catalog'),call<Row[]>(base+'/catalog/services'),call<Row[]>(base+'/critical-escalations').catch(()=>[]),call<Row[]>(base+'/integrations/review-queue').catch(()=>[]),call<Row[]>(base+'/panels').catch(()=>[])]);setRows(worklist??[]);setMetrics(stats??{});setCriticalNotifications(critical??[]);setCatalog(versions??[]);setCatalogServices(services??[]);setEscalations(escalated??[]);setAnalyzerMessages(analyzer??[]);setPanels(panelRows??[]);}catch(e){setError(String(e));}},[base,call]);
 useEffect(()=>{void load();},[load]);
 async function action(path:string,method:string,data:object){
  setBusy(true);setError('');setNotice('');
  try{await call(base+path,{method,body:JSON.stringify(data)});await load();setNotice('Saved successfully.');}
  catch(e){setError(String(e));}finally{setBusy(false);}
 }
 function form(e:FormEvent<HTMLFormElement>,fn:(d:FormData)=>void){e.preventDefault();fn(new FormData(e.currentTarget));}
 async function show(id:string){setSelected(id);setResults([]);try{setResults(await call<Row[]>(base+'/cases/'+id+'/results'));}catch(e){setError(String(e));}}
 async function showIntervals(id:string){
  if(selectedIntervalVersion===id){setSelectedIntervalVersion('');return;}
  setSelectedIntervalVersion(id);
  try{const list=await call<Row[]>(base+'/catalog/'+id+'/reference-intervals');setIntervals(prev=>({...prev,[id]:list??[]}));}
  catch(e){setError(String(e));}
 }
 async function showConversions(id:string){
  if(selectedConversionVersion===id){setSelectedConversionVersion('');return;}
  setSelectedConversionVersion(id);
  try{const list=await call<Row[]>(base+'/catalog/'+id+'/unit-conversions');setUnitConversions(prev=>({...prev,[id]:list??[]}));}
  catch(e){setError(String(e));}
 }
 const val=(d:FormData,k:string)=>String(d.get(k)??'');
 return <section className="panel"><div className="split-heading"><h2>Laboratory workspace</h2><button className="quiet" onClick={()=>void load()}>Refresh</button></div>
 {error&&<p role="alert" className="error">{error}</p>}{notice&&<p role="status">{notice}</p>}
 {criticalNotifications.length>0&&<section className="panel critical-results" aria-label="Critical result acknowledgements">
  <h3>Critical result acknowledgement queue</h3>
  {criticalNotifications.map(n=><article className="list-row" key={String(n.id)}>
   <strong>{String(n.order_number)} · {String(n.status)}</strong>
   <small>Patient {String(n.patient_id)} · {String(n.critical_reason)} · {String(n.result_text)}</small>
   {n.status==='PENDING'&&<form className="inline-form" onSubmit={e=>form(e,d=>void action('/critical-notifications/'+String(n.id)+'/acknowledge','POST',{note:val(d,'acknowledgementNote')}))}>
    <input name="acknowledgementNote" placeholder="Clinical acknowledgement / action taken" required minLength={5} maxLength={4000}/>
    <button disabled={busy}>Acknowledge critical result</button>
   </form>}
   {n.status==='ACKNOWLEDGED'&&<small>Acknowledged {String(n.acknowledged_at)} · {String(n.acknowledgement_note)}</small>}
  </article>)}
 </section>}
 {escalations.length>0&&<section className="panel critical-results" aria-label="Escalated critical result inbox">
  <h3>Backup critical-result escalation inbox</h3>
  {escalations.map(e=><article className="list-row" key={String(e.id)}>
   <strong>Escalation level {String(e.escalation_level)} · {String(e.order_number)} · {String(e.status)}</strong>
   <small>Patient {String(e.patient_id)} · {String(e.critical_reason)} · {String(e.result_text)} · delivered {String(e.delivered_at)}</small>
   {e.status==='PENDING'&&<form className="inline-form" onSubmit={ev=>form(ev,d=>void action('/critical-escalations/'+String(e.id)+'/acknowledge','POST',{note:val(d,'escalationNote')}))}>
    <input name="escalationNote" placeholder="Clinical action taken / acknowledgement" required minLength={5} maxLength={4000}/>
    <button disabled={busy}>Acknowledge escalation</button>
   </form>}
   {e.status==='ACKNOWLEDGED'&&<small>Acknowledged {String(e.acknowledged_at)} · {String(e.acknowledgement_note)}</small>}
  </article>)}
 </section>}
 {analyzerMessages.length>0&&<section className="panel" aria-label="Analyzer integration review queue">
  <h3>Analyzer integration review queue</h3>
  <p>Analyzer messages are quarantined. Acceptance records reviewer disposition and does not verify or publish a clinical result.</p>
  {analyzerMessages.map(m=><article className="list-row" key={String(m.id)}>
   <strong>{String(m.external_test_code)} · {String(m.specimen_reference)} · {String(m.status)}</strong>
   <small>{String(m.adapter_code)} · message {String(m.external_message_id)} · value {String(m.result_value)} {String(m.result_unit??'')} · observed {String(m.observed_at??'not supplied')}</small>
   <form className="inline-form" onSubmit={ev=>form(ev,d=>void action('/integrations/messages/'+String(m.id)+'/decision','POST',{accept:val(d,'accept')==='true',note:val(d,'reviewNote')}))}>
    <select name="accept"><option value="true">Accept for clinical review</option><option value="false">Reject</option></select>
    <input name="reviewNote" placeholder="Review decision and reason" required minLength={5} maxLength={4000}/>
    <button disabled={busy}>Record decision</button>
   </form>
  </article>)}
 </section>}
 <section className="panel" aria-label="Laboratory panel governance">
  <h3>Laboratory panels</h3>
  <p>Panel versions may contain only independently approved test catalogue versions. Approve each panel through a different reviewer.</p>
  <form className="inline-form" onSubmit={e=>form(e,d=>void action('/panels','POST',{panelCode:val(d,'panelCode'),displayName:val(d,'panelName')}))}>
   <input name="panelCode" placeholder="Panel code" required maxLength={80}/>
   <input name="panelName" placeholder="Panel display name" required maxLength={180}/>
   <button disabled={busy}>Create panel draft</button>
  </form>
  {panels.map(panel=><article className="list-row" key={String(panel.id)}>
   <strong>{String(panel.panel_code)} · {String(panel.display_name)} · v{String(panel.version_number)} · {String(panel.status)}</strong>
   <small>{String(panel.test_count)} tests</small>
   {panel.status==='DRAFT'&&<>
    <form className="inline-form" onSubmit={e=>form(e,d=>void action('/panels/'+String(panel.id)+'/items','POST',{
      catalogVersionId:val(d,'catalogVersionId'),displayOrder:Number(val(d,'displayOrder')),required:val(d,'required')==='on'
    }))}>
     <select name="catalogVersionId" required><option value="">Select approved test</option>{catalog.filter(v=>v.status==='APPROVED').map(v=><option key={String(v.id)} value={String(v.id)}>{String(v.test_code)} · {String(v.display_name)} v{String(v.version_number)}</option>)}</select>
     <input name="displayOrder" type="number" min="1" defaultValue={String(Number(panel.test_count??0)+1)} required/>
     <label><input type="checkbox" name="required" defaultChecked/> Required</label>
     <button disabled={busy}>Add test</button>
    </form>
    <form className="inline-form" onSubmit={e=>form(e,d=>void action('/panels/'+String(panel.id)+'/approve','POST',{note:val(d,'panelApprovalNote')}))}>
     <input name="panelApprovalNote" placeholder="Independent panel approval note" required/>
     <button disabled={busy}>Approve panel</button>
    </form>
   </>}
  </article>)}
 </section>
 {metrics&&<section className="list-row"><strong>Turnaround and worklist aging · last 30 days</strong>
  <small>Total {String(metrics.total_cases??0)} · completed {String(metrics.completed_cases??0)} · rejected {String(metrics.rejected_cases??0)} · open {String(metrics.open_cases??0)}</small>
  <small>Order to collection avg {String(metrics.order_to_collection_avg_minutes??0)} min · collection to receipt {String(metrics.collection_to_receipt_avg_minutes??0)} min · receipt to verification {String(metrics.receipt_to_verification_avg_minutes??0)} min</small>
  <small>Requested over 2 hours {String(metrics.requested_over_two_hours??0)} · oldest request {String(metrics.oldest_requested_age_minutes??0)} min</small>
 </section>}
 <section className="panel" aria-label="Versioned laboratory test catalogue">
  <h3>Versioned test catalogue</h3>
  <p>Catalogue values and critical thresholds require independent clinical approval. Enter facility-approved values only.</p>
  <form className="stack" onSubmit={e=>form(e,d=>void action('/catalog','POST',{
   serviceId:val(d,'serviceVersion').split('|')[0],serviceVersionId:val(d,'serviceVersion').split('|')[1],testCode:val(d,'testCode'),
   displayName:val(d,'displayName'),specimenType:val(d,'specimenType'),resultType:val(d,'resultType'),
   unit:val(d,'unit')||null,referenceRangeText:val(d,'referenceRangeText')||null,
   referenceLow:val(d,'referenceLow')||null,referenceHigh:val(d,'referenceHigh')||null,
   criticalLow:val(d,'criticalLow')||null,criticalHigh:val(d,'criticalHigh')||null,
   effectiveFrom:val(d,'effectiveFrom')||null,effectiveTo:val(d,'effectiveTo')||null
  }))}>
   <select name="serviceVersion" required><option value="">Select laboratory service</option>{catalogServices.map(s=><option key={String(s.service_version_id)} value={String(s.service_id)+'|'+String(s.service_version_id)}>{String(s.service_code)} · {String(s.service_name)} · v{String(s.version_number)}</option>)}</select>
   <input name="testCode" placeholder="Test code" required/>
   <input name="displayName" placeholder="Test display name" required/>
   <input name="specimenType" placeholder="Specimen type" required/>
   <select name="resultType"><option>NUMERIC</option><option>TEXT</option><option>QUALITATIVE</option></select>
   <input name="unit" placeholder="Result unit (required for numeric)"/>
   <input name="referenceRangeText" placeholder="Approved reference range text"/>
   <input name="referenceLow" type="number" step="any" placeholder="Reference low"/>
   <input name="referenceHigh" type="number" step="any" placeholder="Reference high"/>
   <input name="criticalLow" type="number" step="any" placeholder="Critical low"/>
   <input name="criticalHigh" type="number" step="any" placeholder="Critical high"/>
   <input name="effectiveFrom" type="date"/>
   <input name="effectiveTo" type="date"/>
   <button disabled={busy}>Create catalogue draft</button>
  </form>
  {catalog.map(v=><article className="list-row" key={String(v.id)}>
   <strong>{String(v.test_code)} · {String(v.display_name)} · v{String(v.version_number)} · {String(v.status)}</strong>
   <small>{String(v.service_name)} · {String(v.specimen_type)} · {String(v.result_type)} · {String(v.unit??'no unit')} · {String(v.reference_range_text??'no reference range')}</small>
   {v.result_type==='NUMERIC'&&<button type="button" className="quiet" onClick={()=>void showConversions(String(v.id))}>
    {selectedConversionVersion===String(v.id)?'Hide unit conversions':'Manage unit conversions'}
   </button>}
   {selectedConversionVersion===String(v.id)&&<>
    <small>Conversions are specific to this test version. The target unit must be the catalogue unit and each conversion needs independent approval.</small>
    {(unitConversions[String(v.id)]??[]).map(conversion=><article className="list-row" key={String(conversion.id)}>
     <strong>{String(conversion.from_unit)} → {String(conversion.to_unit)} · ×{String(conversion.multiplier)} + {String(conversion.offset_value)} · {String(conversion.status)}</strong>
     {conversion.status==='DRAFT'&&<form className="inline-form" onSubmit={e=>form(e,d=>void action('/unit-conversions/'+String(conversion.id)+'/approve','POST',{note:val(d,'conversionApprovalNote')}))}>
      <input name="conversionApprovalNote" placeholder="Independent conversion approval note" required/>
      <button disabled={busy}>Approve conversion</button>
     </form>}
    </article>)}
    {v.status==='APPROVED'&&<form className="inline-form" onSubmit={e=>form(e,d=>void action('/catalog/'+String(v.id)+'/unit-conversions','POST',{
      fromUnit:val(d,'fromUnit'),toUnit:String(v.unit),multiplier:val(d,'multiplier'),offsetValue:val(d,'offsetValue')||'0'
    }))}>
     <input name="fromUnit" placeholder="Incoming analyzer unit" required maxLength={40}/>
     <input value={String(v.unit??'')} readOnly aria-label="Approved target unit"/>
     <input name="multiplier" type="number" min="0.000000000001" step="any" placeholder="Multiplier" required/>
     <input name="offsetValue" type="number" step="any" defaultValue="0" placeholder="Offset"/>
     <button disabled={busy}>Create conversion draft</button>
    </form>}
   </>}
   <button type="button" className="quiet" onClick={()=>void showIntervals(String(v.id))}>
    {selectedIntervalVersion===String(v.id)?'Hide reference intervals':'Manage reference intervals'}
   </button>
   {selectedIntervalVersion===String(v.id)&&<>
    <small>Age bands are in days. The upper age bound is exclusive. Exact sex profiles take priority over ANY; patients without a date of birth use the unbounded ANY profile or the catalogue default.</small>
    {(intervals[String(v.id)]??[]).map(interval=><small key={String(interval.id)}>
     {String(interval.sex_code)} · {String(interval.age_min_days)} to {String(interval.age_max_days??'no upper limit')} days · {String(interval.reference_range_text??'numeric bounds')} · reference {String(interval.reference_low??'')} to {String(interval.reference_high??'')} · critical {String(interval.critical_low??'')} to {String(interval.critical_high??'')} {String(interval.unit)}
    </small>)}
    {v.status==='DRAFT'&&<form className="stack" onSubmit={e=>form(e,d=>void action('/catalog/'+String(v.id)+'/reference-intervals','POST',{
      sexCode:val(d,'sexCode'),ageMinDays:val(d,'ageMinDays')||0,ageMaxDays:val(d,'ageMaxDays')||null,
      unit:val(d,'intervalUnit'),referenceRangeText:val(d,'intervalRangeText')||null,
      referenceLow:val(d,'intervalReferenceLow')||null,referenceHigh:val(d,'intervalReferenceHigh')||null,
      criticalLow:val(d,'intervalCriticalLow')||null,criticalHigh:val(d,'intervalCriticalHigh')||null
    }))}>
     <select name="sexCode"><option>ANY</option><option>MALE</option><option>FEMALE</option><option>UNKNOWN</option></select>
     <input name="ageMinDays" type="number" min="0" defaultValue="0" placeholder="Minimum age in days"/>
     <input name="ageMaxDays" type="number" min="1" placeholder="Maximum age in days, exclusive"/>
     <input name="intervalUnit" defaultValue={String(v.unit??'')} required placeholder="Unit"/>
     <input name="intervalRangeText" placeholder="Reference interval description"/>
     <input name="intervalReferenceLow" type="number" step="any" placeholder="Reference low"/>
     <input name="intervalReferenceHigh" type="number" step="any" placeholder="Reference high"/>
     <input name="intervalCriticalLow" type="number" step="any" placeholder="Critical low"/>
     <input name="intervalCriticalHigh" type="number" step="any" placeholder="Critical high"/>
     <button disabled={busy}>Add reference interval</button>
    </form>}
   </>}
   {v.status==='DRAFT'&&<form className="inline-form" onSubmit={e=>form(e,d=>void action('/catalog/'+String(v.id)+'/approve','POST',{note:val(d,'catalogNote')}))}>
    <input name="catalogNote" placeholder="Independent clinical approval note" required/>
    <button disabled={busy}>Approve version</button>
   </form>}
   {v.status==='APPROVED'&&<form className="inline-form" onSubmit={e=>form(e,d=>void action('/catalog/'+String(v.id)+'/retire','POST',{note:val(d,'catalogNote')}))}>
    <input name="catalogNote" placeholder="Retirement reason" required/>
    <button disabled={busy}>Retire version</button>
   </form>}
  </article>)}
 </section>
 <form className="inline-form" onSubmit={e=>form(e,d=>void action('/cases','POST',{orderId:val(d,'order')}))}><input name="order" placeholder="Authorized laboratory order UUID" required/><button disabled={busy}>Register case</button></form>
 {rows.map(r=><article key={r.id} className="list-row"><strong>{String(r.order_number)} · {String(r.test_name??'Laboratory test')} · {r.status}</strong><small>Patient {String(r.patient_id)} · {String(r.specimen_type??'')} · {String(r.result_type??'')} · {String(r.unit??'')} · reference {String(r.reference_range_text??'')} · {String(r.specimen_reference??'')}</small>
 {['REQUESTED','COLLECTED','RECEIVED','REJECTED'].includes(r.status??'')&&<form className="inline-form" onSubmit={e=>form(e,d=>void action('/cases/'+r.id+'/specimen','POST',{action:val(d,'action'),detail:val(d,'detail')}))}>
 <select name="action">{(r.status==='REQUESTED'||r.status==='REJECTED')?<option>COLLECT</option>:r.status==='COLLECTED'?<><option>RECEIVE</option><option>REJECT</option></>:<option>REJECT</option>}</select><input name="detail" placeholder="Specimen reference / recollection reference / rejection reason"/><button disabled={busy}>Update specimen</button></form>}
 {r.status==='RECEIVED'&&<><form className="stack" onSubmit={e=>form(e,d=>void action('/cases/'+r.id+'/draft','PUT',{
  resultText:r.result_type==='NUMERIC'?'':val(d,'result'),
  numericValue:r.result_type==='NUMERIC'?val(d,'numericValue'):null,
  unit:r.result_type==='NUMERIC'?val(d,'unit'):null,
  criticalFlag:val(d,'criticalFlag')==='on',criticalReason:val(d,'criticalFlag')==='on'?val(d,'criticalReason'):''
 }))}>
 {r.result_type==='NUMERIC'?<><input name="numericValue" type="number" step="any" placeholder="Numeric result" required/><input name="unit" defaultValue={String(r.unit??'')} required/></>:<textarea name="result" placeholder="Result draft" required/>}
 <label><input type="checkbox" name="criticalFlag"/> Manually mark as critical</label>
 <input name="criticalReason" placeholder="Reason required for a manual critical flag"/>
 <button disabled={busy}>Save draft</button></form><button disabled={busy} onClick={()=>void action('/cases/'+r.id+'/verify','POST',{})}>Independently verify</button></>}
 {r.status==='FINAL'&&<><button onClick={()=>void show(r.id)}>View results</button><form className="stack" onSubmit={e=>form(e,d=>void action('/cases/'+r.id+'/amendment','PUT',{
  resultText:r.result_type==='NUMERIC'?'':val(d,'result'),reason:val(d,'reason'),
  numericValue:r.result_type==='NUMERIC'?val(d,'numericValue'):null,unit:r.result_type==='NUMERIC'?val(d,'unit'):null,
  criticalFlag:val(d,'criticalFlag')==='on',criticalReason:val(d,'criticalFlag')==='on'?val(d,'criticalReason'):''
 }))}>
 {r.result_type==='NUMERIC'?<><input name="numericValue" type="number" step="any" placeholder="Amended numeric result" required/><input name="unit" defaultValue={String(r.unit??'')} required/></>:<textarea name="result" placeholder="Amended result" required/>}
 <input name="reason" placeholder="Amendment reason" required/>
 <label><input type="checkbox" name="criticalFlag"/> Manually mark amended result as critical</label>
 <input name="criticalReason" placeholder="Reason required for a manual critical flag"/>
 <button disabled={busy}>Save amendment draft</button></form><button disabled={busy} onClick={()=>void action('/cases/'+r.id+'/amendment/verify','POST',{})}>Verify amendment</button></>}
 </article>)}
 {selected&&<section><h3>Result history</h3>{results.map(r=><p key={r.id}>{String(r.result_numeric??r.result_text)} {String(r.result_unit??'')} · {String(r.result_flag??'UNSPECIFIED')} · range {String(r.reference_range_snapshot??'')} · {String(r.amendment_reason??'Original result')} · {String(r.verified_at)} · {r.critical_flag?'CRITICAL: '+String(r.critical_reason):'Routine'}</p>)}</section>}
 </section>;
}
