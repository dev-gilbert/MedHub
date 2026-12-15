-- Phase 2.2: tenant-wide patient identity with explicit facility access.
-- patient_records remains the origin/provenance record; access is granted per facility.
CREATE TABLE patient_facility_access (
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    patient_id UUID NOT NULL,
    access_status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE'
      CHECK (access_status IN ('ACTIVE','REVOKED')),
    grant_reason VARCHAR(40) NOT NULL DEFAULT 'REGISTRATION',
    granted_by UUID NOT NULL REFERENCES app_users(id),
    granted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_by UUID REFERENCES app_users(id),
    revoked_at TIMESTAMPTZ,
    PRIMARY KEY (tenant_id,facility_id,patient_id),
    FOREIGN KEY (tenant_id,facility_id) REFERENCES facilities(tenant_id,id),
    FOREIGN KEY (tenant_id,patient_id) REFERENCES patient_records(tenant_id,id),
    CHECK ((access_status='ACTIVE' AND revoked_at IS NULL)
        OR (access_status='REVOKED' AND revoked_at IS NOT NULL AND revoked_by IS NOT NULL))
);

INSERT INTO patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason)
SELECT tenant_id,facility_id,id,created_by,'REGISTRATION' FROM patient_records
ON CONFLICT DO NOTHING;

-- PostgreSQL truncates generated long FK names at NAMEDATALEN. Discover and
-- drop only constraints that reference patient_records on these patient tables.
DO $
DECLARE item RECORD;
BEGIN
  FOR item IN
    SELECT conrelid::regclass AS table_name, conname
      FROM pg_constraint
     WHERE contype='f'
       AND confrelid='public.patient_records'::regclass
       AND conrelid IN (
         'public.patient_records'::regclass,
         'public.patient_identifiers'::regclass,
         'public.patient_relationships'::regclass,
         'public.patient_consents'::regclass,
         'public.patient_duplicate_reviews'::regclass,
         'public.patient_merge_history'::regclass,
         'public.appointments'::regclass,
         'public.queue_tickets'::regclass,
         'public.triage_observations'::regclass,
         'public.encounters'::regclass,
         'public.invoices'::regclass,
         'public.follow_up_tasks'::regclass
       )
  LOOP
    EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', item.table_name, item.conname);
  END LOOP;
END $;

-- Replace origin-facility-only patient references with tenant identity plus an
-- explicit active facility-access relationship.
ALTER TABLE patient_records DROP CONSTRAINT patient_records_tenant_id_facility_id_merged_into_patient_id_fkey;
ALTER TABLE patient_records ADD CONSTRAINT fk_patient_merge_target_tenant
  FOREIGN KEY (tenant_id,merged_into_patient_id) REFERENCES patient_records(tenant_id,id);

ALTER TABLE patient_identifiers DROP CONSTRAINT patient_identifiers_tenant_id_facility_id_patient_id_fkey;
ALTER TABLE patient_identifiers ADD CONSTRAINT fk_patient_identifier_identity
  FOREIGN KEY (tenant_id,patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE patient_identifiers ADD CONSTRAINT fk_patient_identifier_facility_access
  FOREIGN KEY (tenant_id,facility_id,patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

ALTER TABLE patient_relationships DROP CONSTRAINT patient_relationships_tenant_id_facility_id_patient_id_fkey;
ALTER TABLE patient_relationships DROP CONSTRAINT patient_relationships_tenant_id_facility_id_related_patient_id_fkey;
ALTER TABLE patient_relationships ADD CONSTRAINT fk_patient_relationship_subject
  FOREIGN KEY (tenant_id,patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE patient_relationships ADD CONSTRAINT fk_patient_relationship_related
  FOREIGN KEY (tenant_id,related_patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE patient_relationships ADD CONSTRAINT fk_patient_relationship_subject_access
  FOREIGN KEY (tenant_id,facility_id,patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);
ALTER TABLE patient_relationships ADD CONSTRAINT fk_patient_relationship_related_access
  FOREIGN KEY (tenant_id,facility_id,related_patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

ALTER TABLE patient_consents DROP CONSTRAINT patient_consents_tenant_id_facility_id_patient_id_fkey;
ALTER TABLE patient_consents ADD CONSTRAINT fk_patient_consent_identity
  FOREIGN KEY (tenant_id,patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE patient_consents ADD CONSTRAINT fk_patient_consent_facility_access
  FOREIGN KEY (tenant_id,facility_id,patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

ALTER TABLE patient_duplicate_reviews DROP CONSTRAINT patient_duplicate_reviews_tenant_id_facility_id_candidate_patient_id_fkey;
ALTER TABLE patient_duplicate_reviews DROP CONSTRAINT patient_duplicate_reviews_tenant_id_facility_id_possible_match_patient_id_fkey;
ALTER TABLE patient_duplicate_reviews ADD CONSTRAINT fk_duplicate_candidate_identity
  FOREIGN KEY (tenant_id,candidate_patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE patient_duplicate_reviews ADD CONSTRAINT fk_duplicate_match_identity
  FOREIGN KEY (tenant_id,possible_match_patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE patient_duplicate_reviews ADD CONSTRAINT fk_duplicate_candidate_access
  FOREIGN KEY (tenant_id,facility_id,candidate_patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);
ALTER TABLE patient_duplicate_reviews ADD CONSTRAINT fk_duplicate_match_access
  FOREIGN KEY (tenant_id,facility_id,possible_match_patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

ALTER TABLE patient_merge_history DROP CONSTRAINT patient_merge_history_tenant_id_facility_id_surviving_patient_id_fkey;
ALTER TABLE patient_merge_history DROP CONSTRAINT patient_merge_history_tenant_id_facility_id_merged_patient_id_fkey;
ALTER TABLE patient_merge_history ADD CONSTRAINT fk_merge_survivor_identity
  FOREIGN KEY (tenant_id,surviving_patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE patient_merge_history ADD CONSTRAINT fk_merge_source_identity
  FOREIGN KEY (tenant_id,merged_patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE patient_merge_history ADD CONSTRAINT fk_merge_survivor_access
  FOREIGN KEY (tenant_id,facility_id,surviving_patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);
ALTER TABLE patient_merge_history ADD CONSTRAINT fk_merge_source_access
  FOREIGN KEY (tenant_id,facility_id,merged_patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

ALTER TABLE appointments DROP CONSTRAINT appointments_tenant_id_facility_id_patient_id_fkey;
ALTER TABLE appointments ADD CONSTRAINT fk_appointment_patient_identity
  FOREIGN KEY (tenant_id,patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE appointments ADD CONSTRAINT fk_appointment_patient_facility_access
  FOREIGN KEY (tenant_id,facility_id,patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

ALTER TABLE queue_tickets DROP CONSTRAINT queue_tickets_tenant_id_facility_id_patient_id_fkey;
ALTER TABLE queue_tickets ADD CONSTRAINT fk_queue_patient_identity
  FOREIGN KEY (tenant_id,patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE queue_tickets ADD CONSTRAINT fk_queue_patient_facility_access
  FOREIGN KEY (tenant_id,facility_id,patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

ALTER TABLE triage_observations DROP CONSTRAINT triage_observations_tenant_id_facility_id_patient_id_fkey;
ALTER TABLE triage_observations ADD CONSTRAINT fk_triage_patient_identity
  FOREIGN KEY (tenant_id,patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE triage_observations ADD CONSTRAINT fk_triage_patient_facility_access
  FOREIGN KEY (tenant_id,facility_id,patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

ALTER TABLE encounters DROP CONSTRAINT encounters_tenant_id_facility_id_patient_id_fkey;
ALTER TABLE encounters ADD CONSTRAINT fk_encounter_patient_identity
  FOREIGN KEY (tenant_id,patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE encounters ADD CONSTRAINT fk_encounter_patient_facility_access
  FOREIGN KEY (tenant_id,facility_id,patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

ALTER TABLE invoices DROP CONSTRAINT invoices_tenant_id_facility_id_patient_id_fkey;
ALTER TABLE invoices ADD CONSTRAINT fk_invoice_patient_identity
  FOREIGN KEY (tenant_id,patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE invoices ADD CONSTRAINT fk_invoice_patient_facility_access
  FOREIGN KEY (tenant_id,facility_id,patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

ALTER TABLE follow_up_tasks DROP CONSTRAINT follow_up_tasks_tenant_id_facility_id_patient_id_fkey;
ALTER TABLE follow_up_tasks ADD CONSTRAINT fk_followup_patient_identity
  FOREIGN KEY (tenant_id,patient_id) REFERENCES patient_records(tenant_id,id);
ALTER TABLE follow_up_tasks ADD CONSTRAINT fk_followup_patient_facility_access
  FOREIGN KEY (tenant_id,facility_id,patient_id)
  REFERENCES patient_facility_access(tenant_id,facility_id,patient_id);

CREATE INDEX idx_patient_facility_access_active
  ON patient_facility_access(tenant_id,facility_id,patient_id)
  WHERE access_status='ACTIVE';
CREATE INDEX idx_patient_records_tenant_name
  ON patient_records(tenant_id,lower(family_name),lower(given_name))
  WHERE record_status='ACTIVE';

ALTER TABLE patient_facility_access ENABLE ROW LEVEL SECURITY;
ALTER TABLE patient_facility_access FORCE ROW LEVEL SECURITY;
CREATE POLICY patient_facility_access_tenant_isolation ON patient_facility_access
  USING (tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
  WITH CHECK (tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);
