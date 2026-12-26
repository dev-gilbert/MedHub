import { useCallback, useEffect, useState } from 'react';
import type { FormEvent } from 'react';

type ApiCall = <T,>(path:string,init?:RequestInit)=>Promise<T>;
type Row = Record<string,unknown>;
type Patient = {id:string;medicalRecordNumber:string;givenName:string;familyName:string};
const text=(r:Row,k:string)=>r[k]==null?'':String(r[k]);
const date=(v:unknown)=>v?new Date(String(v)).toLocaleString():'Not recorded';

export default function PatientGovernanceWorkspace({facilityId,patient,patients=[],call}:{facilityId:string;patient?:Patient|null;patients?:Patient[];call:ApiCall}){
 const [reviews,setReviews]=useState<Row[]>([]),[merges,setMerges]=useState<Row[]>([]);
 const [relationships,setRelationships]=useState<Row[]>([]),[authorities,setAuthorities]=useState<Row[]>([]),[consents,setConsents]=useState<Row[]>([]);
 const [error,setError]=useState(''),[message,setMessage]=useState(''),[busy,setBusy]=useState(false);
 const [proposal,setProposal]=useState<Record<string,{survivor:string;source:string;reason:string}>>({});
 const [decisionReason,setDecisionReason]=useState<Record<string,string>>({});
 const base='/api/v1/facilities/'+facilityId;
 const patientBase=patient?base+'/patients/'+patient.id:'';
 const refreshReviews=useCallback(async()=>{
   const [r,m]=await Promise.all([
     call<Row[]>(base+'/patient-governance/duplicate-reviews'),
     call<Row[]>(base+'/patient-governance/merge-requests')
   ]);
   setReviews(r);setMerges(m);
 },[base,call]);
 const refreshPatient=useCallback(async()=>{
   if(!patient)return;
   const results=await Promise.allSettled([
     call<Row[]>(patientBase+'/relationships'),
     call<Row[]>(patientBase+'/representative-authorities'),
     call<Row[]>(patientBase+'/consents')
   ]);
   if(results[0].status==='fulfilled')setRelationships(results[0].value);
   if(results[1].status==='fulfilled')setAuthorities(results[1].value);
   if(results[2].status==='fulfilled')setConsents(results[2].value);
   if(results.every(v=>v.status==='rejected'))throw new Error('Patient governance records are unavailable or your account lacks the required permissions.');
 },[patientBase,patient,call]);
 useEffect(()=>{let live=true;refreshReviews().catch(e=>{if(live)setError(e instanceof Error?e.message:'Duplicate worklist unavailable.');});return()=>{live=false;};},[refreshReviews]);
 useEffect(()=>{let live=true;if(patient)refreshPatient().catch(e=>{if(live)setError(e instanceof Error?e.message:'Patient governance history unavailable.');});return()=>{live=false;};},[refreshPatient,patient]);
 async function act(fn:()=>Promise<unknown>,success:string,refresh=refreshReviews){
   setBusy(true);setError('');setMessage('');
   try{await fn();await refresh();setMessage(success);}catch(e){setError(e instanceof Error?e.message:'Governance action failed.');}finally{setBusy(false);}
 }
 async function submit(event:FormEvent<HTMLFormElement>,fn:(data:FormData)=>Promise<void>,refresh=refreshPatient){
   event.preventDefault();const form=event.currentTarget;const data=new FormData(form);
   await act(()=>fn(data),'Governance record saved.',refresh);
   form.reset();
 }
 return <div className="patient-governance stack">
   <section className="panel">
    <p className="eyebrow">Patient identity governance</p><h2>Duplicate review worklist</h2>
    <p className="lead">Review potential matches manually. A duplicate decision never merges records by itself.</p>
    <button className="quiet" disabled={busy} onClick={()=>void act(async()=>{},'Worklists refreshed.')}>Refresh worklists</button>

    <form className="stack" onSubmit={e=>{e.preventDefault();const d=new FormData(e.currentTarget);void act(()=>call(base+'/patients/duplicate-reviews',{method:'POST',body:JSON.stringify({
      candidatePatientId:d.get('candidatePatientId'),possibleMatchPatientId:d.get('possibleMatchPatientId'),reason:d.get('reason')
    })}),'Duplicate review opened.');}}>
     <div className="two-column">
      <label>Candidate patient<select name="candidatePatientId" required>{patients.map(p=><option key={p.id} value={p.id}>{p.medicalRecordNumber} · {p.familyName}, {p.givenName}</option>)}</select></label>
      <label>Possible matching patient<select name="possibleMatchPatientId" required>{patients.map(p=><option key={p.id} value={p.id}>{p.medicalRecordNumber} · {p.familyName}, {p.givenName}</option>)}</select></label>
     </div>
     <label>Reason for human review<textarea name="reason" required minLength={5} maxLength={1000}/></label>
     <button className="primary" disabled={busy||patients.length<2}>Open duplicate review</button>
    </form>

    {reviews.length===0?<p className="lead">No duplicate review cases are visible to your account.</p>:<div className="list">{reviews.map(r=>{
      const id=text(r,'id'),status=text(r,'status'),candidate=text(r,'candidate_patient_id'),match=text(r,'possible_match_patient_id');
      const p=proposal[id]??{survivor:match,source:candidate,reason:''};
      return <article className="list-row stack" key={id}>
       <div className="split-heading"><strong>{text(r,'candidate_family_name')}, {text(r,'candidate_given_name')} · {text(r,'candidate_mrn')}</strong><span>{status}</span></div>
       <p>Possible match: {text(r,'match_family_name')}, {text(r,'match_given_name')} · {text(r,'match_mrn')}</p>
       <small>Opened {date(r.created_at)} · {text(r,'review_reason')}</small>
       {status==='OPEN'&&<form className="stack" onSubmit={e=>{e.preventDefault();const d=new FormData(e.currentTarget);void act(()=>call(base+'/patient-governance/duplicate-reviews/'+id+'/decision',{method:'POST',body:JSON.stringify({decision:d.get('decision'),reason:d.get('reason')})}),'Review decision recorded.');}}>
        <label>Decision<select name="decision"><option value="CONFIRMED_DUPLICATE">Confirmed duplicate</option><option value="NOT_DUPLICATE">Not a duplicate</option><option value="ESCALATED">Escalate for further review</option></select></label>
        <label>Evidence and decision reason<textarea name="reason" required minLength={5} maxLength={2000} /></label><button className="primary" disabled={busy}>Record decision</button>
       </form>}
       {status==='CONFIRMED_DUPLICATE'&&<form className="stack" onSubmit={e=>{e.preventDefault();void act(()=>call(base+'/patient-governance/duplicate-reviews/'+id+'/merge-requests',{method:'POST',body:JSON.stringify({survivingPatientId:p.survivor,mergedPatientId:p.source,reason:p.reason})}),'Independent merge approval requested.');}}>
        <strong>Propose a separate merge request</strong>
        <label>Surviving patient<select value={p.survivor} onChange={e=>setProposal(v=>({...v,[id]:{...p,survivor:e.target.value}}))}><option value={candidate}>{text(r,'candidate_mrn')} · candidate</option><option value={match}>{text(r,'match_mrn')} · possible match</option></select></label>
        <label>Patient to mark as merged<select value={p.source} onChange={e=>setProposal(v=>({...v,[id]:{...p,source:e.target.value}}))}><option value={match}>{text(r,'match_mrn')} · possible match</option><option value={candidate}>{text(r,'candidate_mrn')} · candidate</option></select></label>
        <label>Merge justification<textarea required minLength={10} value={p.reason} onChange={e=>setProposal(v=>({...v,[id]:{...p,reason:e.target.value}}))}/></label>
        <button className="primary" disabled={busy||p.survivor===p.source||p.reason.trim().length<10}>Submit for independent approval</button>
       </form>}
      </article>;
    })}</div>}
   </section>
   <section className="panel">
    <p className="eyebrow">Independent merge governance</p><h2>Merge requests</h2>
    <p className="lead">The proposer cannot approve their own request. Execution is a separate audited operation.</p>
    {merges.length===0?<p className="lead">No merge requests are visible to your account.</p>:<div className="list">{merges.map(r=>{
      const id=text(r,'id'),status=text(r,'status');
      return <article className="list-row stack" key={id}>
       <div className="split-heading"><strong>{text(r,'survivor_mrn')} ← {text(r,'merged_mrn')}</strong><span>{status}</span></div>
       <small>{text(r,'survivor_family_name')}, {text(r,'survivor_given_name')} will survive. {text(r,'merged_family_name')}, {text(r,'merged_given_name')} is proposed for merge.</small>
       <p>{text(r,'proposal_reason')}</p>
       {status==='PENDING_APPROVAL'&&<label>Approval / rejection reason<textarea value={decisionReason[id]??''} onChange={e=>setDecisionReason(v=>({...v,[id]:e.target.value}))} minLength={10}/></label>}
       {status==='PENDING_APPROVAL'&&<div className="actions">
        <button className="primary" disabled={busy||(decisionReason[id]??'').trim().length<10} onClick={()=>void act(()=>call(base+'/patient-governance/merge-requests/'+id+'/approve',{method:'POST',body:JSON.stringify({reason:decisionReason[id]})}),'Merge independently approved.')}>Approve</button>
        <button className="quiet danger" disabled={busy||(decisionReason[id]??'').trim().length<10} onClick={()=>void act(()=>call(base+'/patient-governance/merge-requests/'+id+'/reject',{method:'POST',body:JSON.stringify({reason:decisionReason[id]})}),'Merge request rejected.')}>Reject</button>
       </div>}
       {status==='APPROVED'&&<button className="primary" disabled={busy} onClick={()=>{if(window.confirm('Execute this approved patient merge? This operation is transactional and cannot be silently undone.'))void act(()=>call(base+'/patient-governance/merge-requests/'+id+'/execute',{method:'POST'}),'Approved patient merge executed.');}}>Execute approved merge</button>}
       {status==='EXECUTED'&&<small>Executed {date(r.executed_at)}. The original identity and invoice provenance are retained.</small>}
      </article>;
    })}</div>}
   </section>
   {patient&&<section className="panel">
    <p className="eyebrow">Patient representative governance</p><h2>{patient.givenName} {patient.familyName}</h2>
    <div className="two-column">
     <form className="stack" onSubmit={e=>submit(e,d=>call(patientBase+'/relationships',{method:'POST',body:JSON.stringify({
       relationshipType:d.get('relationshipType'),contactName:d.get('contactName'),contactPhone:d.get('contactPhone'),
       authorizationScope:d.get('authorizationScope'),validUntil:d.get('validUntil')?new Date(String(d.get('validUntil'))).toISOString():null
     })}))}>
      <h3>Record guardian / representative relationship</h3>
      <label>Relationship<select name="relationshipType"><option>GUARDIAN</option><option>PARENT</option><option>CAREGIVER</option><option>PROXY</option><option>EMERGENCY_CONTACT</option></select></label>
      <label>Representative name<input name="contactName" required maxLength={180}/></label><label>Phone<input name="contactPhone" maxLength={40}/></label>
      <label>Relationship access scope<select name="authorizationScope"><option value="CONTACT_ONLY">Contact only</option><option value="APPOINTMENTS">Appointment assistance</option><option value="RECORD_ACCESS">Record access</option><option value="PORTAL_PROXY">Portal proxy</option></select></label>
      <label>Valid until<input name="validUntil" type="datetime-local"/></label><button className="primary" disabled={busy}>Save relationship</button>
     </form>
     <form className="stack" onSubmit={e=>{if(new FormData(e.currentTarget).getAll('scopes').length===0){e.preventDefault();setError('Select at least one representative authority scope.');return;}void submit(e,d=>call(patientBase+'/representative-authorities',{method:'POST',body:JSON.stringify({
       relationshipId:d.get('relationshipId'),authorityType:d.get('authorityType'),scopes:d.getAll('scopes'),
       verificationMethod:d.get('verificationMethod'),evidenceReference:d.get('evidenceReference')||null,
       validUntil:d.get('validUntil')?new Date(String(d.get('validUntil'))).toISOString():null
     })}));}}>
      <h3>Verify representative authority</h3>
      <label>Relationship<select name="relationshipId" required>{relationships.filter(r=>!r.revoked_at&&r.relationship_type!=='EMERGENCY_CONTACT').map(r=><option key={text(r,'id')} value={text(r,'id')}>{text(r,'relationship_type')} · {text(r,'contact_name')}</option>)}</select></label>
      <label>Authority basis<select name="authorityType"><option>PARENTAL_RESPONSIBILITY</option><option>LEGAL_GUARDIAN</option><option>COURT_APPOINTED</option><option>PATIENT_DELEGATE</option><option>OTHER_VERIFIED</option></select></label>
      <label>Verification method<select name="verificationMethod"><option>DOCUMENT_REVIEW</option><option>FACILITY_ATTESTATION</option><option>COURT_ORDER</option><option>OTHER_APPROVED</option></select></label>
      <fieldset><legend>Permitted scopes</legend>{['APPOINTMENT_ASSISTANCE','REGISTRATION_ASSISTANCE','COMMUNICATION','RECORD_ACCESS','PORTAL_PROXY','CONSENT_DECISION'].map(s=><label key={s}><input type="checkbox" name="scopes" value={s}/> {s.replaceAll('_',' ').toLowerCase()}</label>)}</fieldset>
      <label>Evidence reference<input name="evidenceReference" maxLength={240}/></label><label>Valid until<input name="validUntil" type="datetime-local"/></label>
      <button className="primary" disabled={busy||!relationships.some(r=>!r.revoked_at&&r.relationship_type!=='EMERGENCY_CONTACT')}>Record verified authority</button>
     </form>
    </div>
    <h3>Relationships and authorities</h3>
    <div className="list">{relationships.map(r=><div className="list-row" key={text(r,'id')}><strong>{text(r,'relationship_type')} · {text(r,'contact_name')}</strong><small>{text(r,'authorization_scope')} · {text(r,'revoked_at')?'Revoked':'Active'} · until {date(r.valid_until)}</small>{!r.revoked_at&&<button className="quiet danger" disabled={busy} onClick={()=>{const reason=window.prompt('Reason for revoking this relationship (minimum 5 characters):');if(reason&&reason.trim().length>=5)void act(()=>call(patientBase+'/relationships/'+text(r,'id')+'/revoke',{method:'POST',body:JSON.stringify({reason})}),'Relationship and dependent authority revoked.',refreshPatient);}}>Revoke relationship</button>}</div>)}</div>
    <div className="list">{authorities.map(a=><div className="list-row" key={text(a,'id')}><strong>{text(a,'authority_type')}</strong>{!a.revoked_at&&<details><summary>Independently re-verify authority</summary><form className="stack" onSubmit={e=>{e.preventDefault();const d=new FormData(e.currentTarget);void act(()=>call(patientBase+'/representative-authorities/'+text(a,'id')+'/reverify',{method:'POST',body:JSON.stringify({reason:d.get('reason'),authority:{relationshipId:a.relationship_id,authorityType:a.authority_type,scopes:a.scopes,verificationMethod:d.get('method'),evidenceReference:d.get('evidence'),validUntil:d.get('until')?new Date(String(d.get('until'))).toISOString():null}})}),'Authority replaced after independent re-verification.',refreshPatient);}}><label>Verification method<select name="method"><option>DOCUMENT_REVIEW</option><option>FACILITY_ATTESTATION</option><option>COURT_ORDER</option><option>OTHER_APPROVED</option></select></label><label>Evidence reference<input name="evidence" required maxLength={240}/></label><label>New expiry<input name="until" type="datetime-local"/></label><label>Reason<textarea name="reason" required minLength={5} maxLength={2000}/></label><button className="primary" disabled={busy}>Replace verified authority</button></form></details>}<small>{Array.isArray(a.scopes)?(a.scopes as string[]).join(', '):String(a.scopes)} · verified {date(a.verified_at)} · {text(a,'revoked_at')?'Revoked':'Active'}</small>{!a.revoked_at&&<button className="quiet danger" disabled={busy} onClick={()=>{const reason=window.prompt('Reason for revoking this authority (minimum 5 characters):');if(reason&&reason.trim().length>=5)void act(()=>call(patientBase+'/representative-authorities/'+text(a,'id')+'/revoke',{method:'POST',body:JSON.stringify({reason})}),'Representative authority revoked.',refreshPatient);}}>Revoke authority</button>}</div>)}</div>
   </section>}
   {patient&&<section className="panel">
    <p className="eyebrow">Consent ledger</p><h2>Consent history</h2>
    <form className="stack" onSubmit={e=>submit(e,d=>call(patientBase+'/consents',{method:'POST',body:JSON.stringify({
      consentType:d.get('consentType'),purposeCode:d.get('purposeCode'),status:d.get('status'),scopeJson:d.get('scopeJson')||'{}',
      policyVersion:d.get('policyVersion'),formVersion:d.get('formVersion')||null,captureMethod:d.get('captureMethod'),
      representativeAuthorityId:d.get('representativeAuthorityId')||null,evidenceReference:d.get('evidenceReference')||null,
      effectiveAt:d.get('effectiveAt')?new Date(String(d.get('effectiveAt'))).toISOString():null,
      expiresAt:d.get('expiresAt')?new Date(String(d.get('expiresAt'))).toISOString():null
    })}))}>
     <div className="two-column"><label>Consent type<input name="consentType" required maxLength={60} placeholder="e.g. CARE"/></label><label>Purpose code<input name="purposeCode" required maxLength={80} placeholder="e.g. CARE_DELIVERY"/></label></div>
     <label>Decision<select name="status"><option>GRANTED</option><option>REFUSED</option><option>WITHDRAWN</option><option>EXPIRED</option></select></label>
     <label>Scope JSON<input name="scopeJson" defaultValue="{}" required/></label><div className="two-column"><label>Policy version<input name="policyVersion" required maxLength={40}/></label><label>Form version<input name="formVersion" maxLength={40}/></label></div>
     <label>Capture method<select name="captureMethod"><option>IN_PERSON</option><option>PAPER_DIGITIZED</option><option>PATIENT_PORTAL</option><option>AUTHORIZED_PROXY</option></select></label>
     <label>Representative authority for proxy consent<select name="representativeAuthorityId"><option value="">Patient directly</option>{authorities.filter(a=>!a.revoked_at).map(a=><option key={text(a,'id')} value={text(a,'id')}>{text(a,'authority_type')}</option>)}</select></label>
     <div className="two-column"><label>Effective from<input name="effectiveAt" type="datetime-local"/></label><label>Expires at<input name="expiresAt" type="datetime-local"/></label></div><label>Evidence reference<input name="evidenceReference" maxLength={240}/></label><button className="primary" disabled={busy}>Record consent decision</button>
    </form>
    <div className="list">{consents.map(c=><div className="list-row" key={text(c,'id')}><div className="split-heading"><strong>{text(c,'consent_type')} · {text(c,'purpose_code')}</strong><span>{text(c,'status')}</span></div><small>{text(c,'capture_method')} · captured by {text(c,'captured_by')} · effective {date(c.effective_at)} · expires {date(c.expires_at)} · evidence {text(c,'evidence_reference')||'not supplied'}</small></div>)}</div>
   </section>}
   {message&&<p className="notice" role="status">{message}</p>}{error&&<p className="error" role="alert">{error}</p>}
 </div>;
}
