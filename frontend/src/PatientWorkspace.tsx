import { useState } from 'react';
import type { FormEvent } from 'react';
import PatientGovernanceWorkspace from './PatientGovernanceWorkspace';

type Patient = {
  id: string;
  medicalRecordNumber: string;
  givenName: string;
  middleName?: string | null;
  familyName: string;
  dateOfBirth?: string | null;
  phone?: string | null;
  status: string;
};

type ApiCall = <T,>(path: string, init?: RequestInit) => Promise<T>;
import PatientChart from './PatientChart';

export default function PatientWorkspace({ facilityId, call }: { facilityId: string; call: ApiCall }) {
  const [query, setQuery] = useState('');
  const [patients, setPatients] = useState<Patient[]>([]);
  const [duplicateCandidates, setDuplicateCandidates] = useState<Patient[]>([]);
  const [searching, setSearching] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [message, setMessage] = useState('');
  const [selectedPatient, setSelectedPatient] = useState<Patient | null>(null);

  async function search(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setSearching(true); setError(''); setMessage('');
    try {
      const result = await call<Patient[]>(`/api/v1/facilities/${facilityId}/patients?${new URLSearchParams({ query })}`);
      setPatients(result);
      if (!result.length) setMessage('No matching patient records. Confirm the search before registering a new patient.');
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Patient search failed.');
    } finally { setSearching(false); }
  }

  async function register(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setSaving(true); setError(''); setMessage(''); setDuplicateCandidates([]);
    const formElement = event.currentTarget;
    const form = new FormData(formElement);
    const payload = Object.fromEntries(form.entries());
    if (!payload.dateOfBirth) delete payload.dateOfBirth;
    if (!payload.identifierValue) { delete payload.identifierType; delete payload.assigningAuthority; }
    try {
      const created = await call<Patient>(`/api/v1/facilities/${facilityId}/patients`, {
        method: 'POST', body: JSON.stringify(payload),
      });
      setPatients(current => [created, ...current]);
      setMessage(`Patient registered. Medical record number: ${created.medicalRecordNumber}`);
      formElement.reset();
    } catch (e) {
      const detail = e instanceof Error ? e.message : '';
      try {
        const parsed = JSON.parse(detail) as { code?: string; message?: string; candidates?: Patient[] };
        if (parsed.code === 'POSSIBLE_DUPLICATES_REQUIRE_REVIEW') {
          setDuplicateCandidates(parsed.candidates ?? []);
          setError(parsed.message ?? 'Potential duplicate records require human review.');
        } else setError(detail || 'Patient registration failed.');
      } catch {
        setError(detail || 'Patient registration failed. Review possible duplicates before retrying.');
      }
    } finally { setSaving(false); }
  }

  return <div className="patient-workspace">
    <div className="two-column">
      <section className="panel">
        <p className="eyebrow">Patient administration</p>
        <h2>Find a patient</h2>
        <p className="lead">Search by medical record number, name, phone or registered identifier before creating a new record.</p>
        <form className="stack" onSubmit={search}>
          <label>Patient search<input value={query} onChange={e => setQuery(e.target.value)} minLength={2} required placeholder="MRN, name, phone or identifier"/></label>
          <button className="primary" disabled={searching || query.trim().length < 2}>{searching ? 'Searching…' : 'Search records'}</button>
        </form>
      </section>
      <section className="panel">
        <p className="eyebrow">New registration</p>
        <h2>Register a patient</h2>
        <p className="lead">Registration is blocked when likely duplicates are found. A records officer must review candidates.</p>
        <form className="stack" onSubmit={register}>
          <label>Given name<input name="givenName" required maxLength={120}/></label>
          <label>Middle name<input name="middleName" maxLength={120}/></label>
          <label>Family name<input name="familyName" required maxLength={120}/></label>
          <label>Date of birth<input name="dateOfBirth" type="date"/></label>
          <label>Administrative sex<select name="administrativeSex" defaultValue="UNKNOWN"><option value="UNKNOWN">Unknown / not recorded</option><option value="FEMALE">Female</option><option value="MALE">Male</option><option value="INTERSEX">Intersex</option><option value="NOT_RECORDED">Not recorded</option></select></label>
          <label>Phone<input name="phone" maxLength={40}/></label>
          <label>Email<input name="email" type="email" maxLength={320}/></label>
          <label>National / external identifier<input name="identifierValue" maxLength={160}/></label>
          <input type="hidden" name="identifierType" value="NATIONAL_ID"/>
          <input type="hidden" name="assigningAuthority" value="RW"/>
          <label>District<input name="district" maxLength={120}/></label>
          <label>Address<input name="addressLine" maxLength={240}/></label>
          <button className="primary" disabled={saving}>{saving ? 'Registering…' : 'Register patient'}</button>
        </form>
      </section>
    </div>
    {message && <p className="notice" role="status">{message}</p>}
    {error && <p className="error" role="alert">{error}</p>}
    {duplicateCandidates.length > 0 && <section className="panel">
      <p className="eyebrow">Duplicate review required</p><h2>Potential existing matches</h2>
      <p className="lead">Do not register another record until an authorized records officer has reviewed these candidates. If one is the same person, continue with that existing record.</p>
      <div className="list">{duplicateCandidates.map(candidate => <article className="list-row" key={candidate.id}>
        <div className="split-heading"><strong>{candidate.familyName}, {candidate.givenName} {candidate.middleName ?? ''}</strong><span>{candidate.medicalRecordNumber}</span></div>
        <small>{candidate.dateOfBirth ?? 'Date of birth not recorded'} · {candidate.phone ?? 'No phone'}</small>
      </article>)}</div>
    </section>}
    <PatientGovernanceWorkspace facilityId={facilityId} patient={selectedPatient} patients={patients} call={call} />
    {selectedPatient && <PatientChart facilityId={facilityId} patient={selectedPatient} call={call} onClose={() => setSelectedPatient(null)} />}
    <section className="panel">
      <div className="split-heading"><div><p className="eyebrow">Facility patient index</p><h2>Search results</h2></div><span>{patients.length} records</span></div>
      {patients.length === 0 ? <p className="lead">Search for an existing patient to begin.</p> : <div className="list">
        {patients.map(patient => <button type="button" className={selectedPatient?.id === patient.id ? 'list-row selected' : 'list-row'} key={patient.id} onClick={() => setSelectedPatient(patient)}>
          <div className="split-heading"><strong>{patient.familyName}, {patient.givenName} {patient.middleName ?? ''}</strong><span>{patient.medicalRecordNumber}</span></div>
          <small>{patient.dateOfBirth ?? 'Date of birth not recorded'} · {patient.phone ?? 'No phone'} · {patient.status} · Open chart →</small>
        </button>)}
      </div>}
    </section>
  </div>;
}
