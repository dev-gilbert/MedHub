-- Keep the exact patient consent subjects and scope for secondary-use exports so
-- download authorization can be re-evaluated after a later withdrawal.
ALTER TABLE public.report_export_requests
  ADD CONSTRAINT uq_report_export_tenant_facility_id UNIQUE(tenant_id,facility_id,id);

CREATE TABLE public.report_export_consent_subjects (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  export_id UUID NOT NULL,
  patient_id UUID NOT NULL,
  policy_version VARCHAR(40) NOT NULL,
  required_scope JSONB NOT NULL CHECK(required_scope<>'{}'::jsonb),
  consent_checked_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE(tenant_id,facility_id,export_id,patient_id),
  FOREIGN KEY(tenant_id,facility_id,export_id) REFERENCES public.report_export_requests(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,patient_id)
    REFERENCES public.patient_records(tenant_id,facility_id,id)
);

ALTER TABLE public.report_export_consent_subjects ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.report_export_consent_subjects FORCE ROW LEVEL SECURITY;
CREATE POLICY report_export_consent_subject_tenant_isolation
  ON public.report_export_consent_subjects
  USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
  WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE INDEX report_export_consent_subjects_by_export
  ON public.report_export_consent_subjects(tenant_id,facility_id,export_id);

CREATE OR REPLACE FUNCTION public.medhub_reject_report_export_consent_subject_mutation()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'Export consent subject evidence is immutable' USING ERRCODE='42501';
END $$;

CREATE TRIGGER report_export_consent_subject_immutable
  BEFORE UPDATE OR DELETE ON public.report_export_consent_subjects
  FOR EACH ROW EXECUTE FUNCTION public.medhub_reject_report_export_consent_subject_mutation();
