import {useCallback,useEffect,useState} from 'react';
import type {FormEvent} from 'react';
type Call=<T,>(path:string,init?:RequestInit)=>Promise<T>;
type Row={id:string;status?:string;[key:string]:unknown};
export default function LaboratoryWorkspace({facilityId,call}:{facilityId:string;call:Call}){
 const base='/api/v1/facilities/'+facilityId+'/laboratory';
 const [rows,setRows]=useState<Row[]>([]),[selected,setSelected]=useState(''),[results,setResults]=useState<Row[]>([]);
 const [error,setError]=useState(''),[busy,setBusy]=useState(false),[notice,setNotice]=useState('');
 const load=useCallback(async()=>{try{setRows(await call<Row[]>(base+'/worklist'));}catch(e){setError(String(e));}},[base,call]);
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
 <form className="inline-form" onSubmit={e=>form(e,d=>void action('/cases','POST',{orderId:val(d,'order')}))}><input name="order" placeholder="Authorized laboratory order UUID" required/><button disabled={busy}>Register case</button></form>
 {rows.map(r=><article key={r.id} className="list-row"><strong>{String(r.order_number)} · {r.status}</strong><small>Patient {String(r.patient_id)} · {String(r.specimen_reference??'')}</small>
 {['REQUESTED','COLLECTED','RECEIVED','REJECTED'].includes(r.status??'')&&<form className="inline-form" onSubmit={e=>form(e,d=>void action('/cases/'+r.id+'/specimen','POST',{action:val(d,'action'),detail:val(d,'detail')}))}>
 <select name="action">{(r.status==='REQUESTED'||r.status==='REJECTED')?<option>COLLECT</option>:r.status==='COLLECTED'?<><option>RECEIVE</option><option>REJECT</option></>:<option>REJECT</option>}</select><input name="detail" placeholder="Specimen reference / recollection reference / rejection reason"/><button disabled={busy}>Update specimen</button></form>}
 {r.status==='RECEIVED'&&<><form className="stack" onSubmit={e=>form(e,d=>void action('/cases/'+r.id+'/draft','PUT',{resultText:val(d,'result')}))}><textarea name="result" placeholder="Result draft" required/><button disabled={busy}>Save draft</button></form><button disabled={busy} onClick={()=>void action('/cases/'+r.id+'/verify','POST',{})}>Independently verify</button></>}
 {r.status==='FINAL'&&<><button onClick={()=>void show(r.id)}>View results</button><form className="stack" onSubmit={e=>form(e,d=>void action('/cases/'+r.id+'/amendment','PUT',{resultText:val(d,'result'),reason:val(d,'reason')}))}><textarea name="result" placeholder="Amended result" required/><input name="reason" placeholder="Amendment reason" required/><button disabled={busy}>Save amendment draft</button></form><button disabled={busy} onClick={()=>void action('/cases/'+r.id+'/amendment/verify','POST',{})}>Verify amendment</button></>}
 </article>)}
 {selected&&<section><h3>Result history</h3>{results.map(r=><p key={r.id}>{String(r.result_text)} · {String(r.amendment_reason??'Original result')} · {String(r.verified_at)}</p>)}</section>}
 </section>;
}
