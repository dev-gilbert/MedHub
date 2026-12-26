-- V45: immutable row-level provenance for operational records reparented by patient merge.
ALTER TABLE patient_merge_requests
  ADD CONSTRAINT uq_patient_merge_request_tenant_facility_id
  UNIQUE (tenant_id,facility_id,id);

CREATE TABLE patient_merge_record_provenance (
  id UUID NOT NULL DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  merge_request_id UUID NOT NULL,
  resource_type VARCHAR(32) NOT NULL CHECK (resource_type IN (
    'APPOINTMENT','QUEUE_TICKET','TRIAGE_OBSERVATION','ENCOUNTER','CLINICAL_ORDER','FOLLOW_UP_TASK'
  )),
  resource_id UUID NOT NULL,
  original_patient_id UUID NOT NULL,
  surviving_patient_id UUID NOT NULL,
  captured_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id,id),
  FOREIGN KEY (tenant_id,facility_id,merge_request_id)
    REFERENCES patient_merge_requests(tenant_id,facility_id,id),
  FOREIGN KEY (tenant_id,original_patient_id)
    REFERENCES patient_records(tenant_id,id),
  FOREIGN KEY (tenant_id,surviving_patient_id)
    REFERENCES patient_records(tenant_id,id),
  CHECK (original_patient_id<>surviving_patient_id),
  UNIQUE (tenant_id,facility_id,merge_request_id,resource_type,resource_id)
);

CREATE INDEX idx_merge_record_provenance_resource
  ON patient_merge_record_provenance(tenant_id,facility_id,resource_type,resource_id,captured_at);

CREATE INDEX idx_merge_record_provenance_identity
  ON patient_merge_record_provenance(tenant_id,facility_id,surviving_patient_id,original_patient_id);

CREATE FUNCTION public.medhub_reject_merge_record_provenance_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'Patient merge record provenance is append-only';
END $$;

CREATE TRIGGER trg_merge_record_provenance_append_only
  BEFORE UPDATE OR DELETE ON patient_merge_record_provenance
  FOR EACH ROW EXECUTE FUNCTION public.medhub_reject_merge_record_provenance_mutation();

ALTER TABLE patient_merge_record_provenance ENABLE ROW LEVEL SECURITY;
ALTER TABLE patient_merge_record_provenance FORCE ROW LEVEL SECURITY;
CREATE POLICY patient_merge_record_provenance_tenant_isolation
  ON patient_merge_record_provenance
  USING (tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
  WITH CHECK (tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);
