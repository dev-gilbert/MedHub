import {useCallback,useEffect,useState} from 'react';
import type {FormEvent} from 'react';
type Call=<T,>(path:string,init?:RequestInit)=>Promise<T>;
type Row={id:string;status?:string;[key:string]:unknown};
export default function LaboratoryWorkspace({facilityId,call}:{facilityId:string;call:Call}){
 const base='/api/v1/facilities/'+facilityId+'/laboratory';
 const [rows,setRows]=useState<Row[]>([]),[selected,setSelected]=useState(''),[results,setResults]=useState<Row[]>([]),[criticalNotifications,setCriticalNotifications]=useState<Row[]>([]),[metrics,setMetrics]=useState<Record<string,unknown>|null>(null);
 const [error,setError]=useState(''),[busy,setBusy]=useState(false),[notice,setNotice]=useState('');
 const load=useCallback(async()=>{try{const [worklist,stats,critical]=await Promise.all([call<Row[]>(base+'/worklist'),call<Record<string,unknown>>(base+'/metrics/turnaround'),call<Row[]>(base+'/critical-notifications')]);setRows(worklist);setMetrics(stats);setCriticalNotifications(critical);}catch(e){setError(String(e));}},[base,call]);
 useEffect(()=>{void load();},[load]);
 async function action(path:string,method:string,data:object){
  setBusy(true);setError('');setNotice('');
  try{await call(base+path,{method,body:JSON.stringify(data)});await load();setNotice('Saved successfully.');}
  catch(e){setError(String(e));}finally{setBusy(false);}
 }
 function form(e:FormEvent<HTMLFormElement>,fn:(d:FormData)=>void){e.preventDefault();fn(new FormData(e.currentTarget));}
 async function show(id:string){setSelected(id);setResults([]);try{setResults(await call<Row[]>(base+'/cases/'+id+'/results'));}catch(e){setError(String(e));}}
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
 {metrics&&<section className="list-row"><strong>Turnaround and worklist aging · last 30 days</strong>
  <small>Total {String(metrics.total_cases??0)} · completed {String(metrics.completed_cases??0)} · rejected {String(metrics.rejected_cases??0)} · open {String(metrics.open_cases??0)}</small>
  <small>Order to collection avg {String(metrics.order_to_collection_avg_minutes??0)} min · collection to receipt {String(metrics.collection_to_receipt_avg_minutes??0)} min · receipt to verification {String(metrics.receipt_to_verification_avg_minutes??0)} min</small>
  <small>Requested over 2 hours {String(metrics.requested_over_two_hours??0)} · oldest request {String(metrics.oldest_requested_age_minutes??0)} min</small>
 </section>}
 <form className="inline-form" onSubmit={e=>form(e,d=>void action('/cases','POST',{orderId:val(d,'order')}))}><input name="order" placeholder="Authorized laboratory order UUID" required/><button disabled={busy}>Register case</button></form>
 {rows.map(r=><article key={r.id} className="list-row"><strong>{String(r.order_number)} · {r.status}</strong><small>Patient {String(r.patient_id)} · {String(r.specimen_reference??'')}</small>
 {['REQUESTED','COLLECTED','RECEIVED','REJECTED'].includes(r.status??'')&&<form className="inline-form" onSubmit={e=>form(e,d=>void action('/cases/'+r.id+'/specimen','POST',{action:val(d,'action'),detail:val(d,'detail')}))}>
 <select name="action">{(r.status==='REQUESTED'||r.status==='REJECTED')?<option>COLLECT</option>:r.status==='COLLECTED'?<><option>RECEIVE</option><option>REJECT</option></>:<option>REJECT</option>}</select><input name="detail" placeholder="Specimen reference / recollection reference / rejection reason"/><button disabled={busy}>Update specimen</button></form>}
 {r.status==='RECEIVED'&&<><form className="stack" onSubmit={e=>form(e,d=>void action('/cases/'+r.id+'/draft','PUT',{resultText:val(d,'result'),criticalFlag:val(d,'criticalFlag')==='on',criticalReason:val(d,'criticalFlag')==='on'?val(d,'criticalReason'):''}))}><textarea name="result" placeholder="Result draft" required/><label><input type="checkbox" name="criticalFlag"/> Mark as critical result</label><input name="criticalReason" placeholder="Reason required for a critical result"/><button disabled={busy}>Save draft</button></form><button disabled={busy} onClick={()=>void action('/cases/'+r.id+'/verify','POST',{})}>Independently verify</button></>}
 {r.status==='FINAL'&&<><button onClick={()=>void show(r.id)}>View results</button><form className="stack" onSubmit={e=>form(e,d=>void action('/cases/'+r.id+'/amendment','PUT',{resultText:val(d,'result'),reason:val(d,'reason'),criticalFlag:val(d,'criticalFlag')==='on',criticalReason:val(d,'criticalFlag')==='on'?val(d,'criticalReason'):''}))}><textarea name="result" placeholder="Amended result" required/><input name="reason" placeholder="Amendment reason" required/><label><input type="checkbox" name="criticalFlag"/> Mark amended result as critical</label><input name="criticalReason" placeholder="Reason required for a critical result"/><button disabled={busy}>Save amendment draft</button></form><button disabled={busy} onClick={()=>void action('/cases/'+r.id+'/amendment/verify','POST',{})}>Verify amendment</button></>}
 </article>)}
 {selected&&<section><h3>Result history</h3>{results.map(r=><p key={r.id}>{String(r.result_text)} · {String(r.amendment_reason??'Original result')} · {String(r.verified_at)} · {r.critical_flag?'CRITICAL: '+String(r.critical_reason):'Routine'}</p>)}</section>}
 </section>;
}
