-- Phase 3 pharmacy: facility-governed formulary, allergy, interaction and dose controls.
ALTER TABLE public.pharmacy_prescriptions
  ADD COLUMN dose_amount numeric(12,4),
  ADD COLUMN dose_unit varchar(40),
  ADD COLUMN frequency_per_day numeric(6,2),
  ADD COLUMN duration_days integer,
  ADD CONSTRAINT ck_pharmacy_structured_dose_all_or_none CHECK(
    (dose_amount IS NULL AND dose_unit IS NULL AND frequency_per_day IS NULL AND duration_days IS NULL)
    OR (dose_amount>0 AND length(trim(dose_unit))>0 AND frequency_per_day>0 AND duration_days>0)
  );

CREATE TABLE public.pharmacy_formulary_rules (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  medication_id uuid NOT NULL,
  decision text NOT NULL CHECK(decision IN ('APPROVED','RESTRICTED','EXCLUDED')),
  clinical_note text NOT NULL CHECK(length(trim(clinical_note))>0),
  status text NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','APPROVED','RETIRED')),
  created_by uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  approved_by uuid REFERENCES public.app_users(id),
  approved_at timestamptz,
  approval_note text,
  UNIQUE(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,medication_id)
    REFERENCES public.pharmacy_medications(tenant_id,facility_id,id),
  CHECK((status='DRAFT' AND approved_by IS NULL AND approved_at IS NULL AND approval_note IS NULL)
     OR (status IN ('APPROVED','RETIRED') AND approved_by IS NOT NULL AND approved_at IS NOT NULL
         AND approval_note IS NOT NULL AND length(trim(approval_note))>0))
);
CREATE UNIQUE INDEX pharmacy_one_approved_formulary_rule
  ON public.pharmacy_formulary_rules(tenant_id,facility_id,medication_id) WHERE status='APPROVED';

CREATE TABLE public.patient_medication_allergies (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  patient_id uuid NOT NULL,
  medication_id uuid NOT NULL,
  allergen_code varchar(100) NOT NULL,
  allergen_label varchar(180) NOT NULL,
  reaction text NOT NULL,
  severity text NOT NULL CHECK(severity IN ('MILD','MODERATE','SEVERE','LIFE_THREATENING','UNKNOWN')),
  status text NOT NULL DEFAULT 'ACTIVE' CHECK(status IN ('ACTIVE','RESOLVED')),
  recorded_by uuid NOT NULL REFERENCES public.app_users(id),
  recorded_at timestamptz NOT NULL DEFAULT now(),
  resolved_by uuid REFERENCES public.app_users(id),
  resolved_at timestamptz,
  resolution_note text,
  UNIQUE(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,patient_id)
    REFERENCES public.patient_records(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,medication_id)
    REFERENCES public.pharmacy_medications(tenant_id,facility_id,id),
  CHECK((status='ACTIVE' AND resolved_by IS NULL AND resolved_at IS NULL AND resolution_note IS NULL)
     OR (status='RESOLVED' AND resolved_by IS NOT NULL AND resolved_at IS NOT NULL
         AND resolution_note IS NOT NULL AND length(trim(resolution_note))>0))
);
CREATE UNIQUE INDEX pharmacy_one_active_patient_medication_allergy
  ON public.patient_medication_allergies(tenant_id,facility_id,patient_id,medication_id,allergen_code)
  WHERE status='ACTIVE';

CREATE TABLE public.pharmacy_interaction_rules (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  medication_a_id uuid NOT NULL,
  medication_b_id uuid NOT NULL,
  severity text NOT NULL CHECK(severity IN ('MODERATE','MAJOR','CONTRAINDICATED')),
  action text NOT NULL CHECK(action IN ('BLOCK','REQUIRE_REVIEW')),
  clinical_note text NOT NULL CHECK(length(trim(clinical_note))>0),
  status text NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','APPROVED','RETIRED')),
  created_by uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  approved_by uuid REFERENCES public.app_users(id),
  approved_at timestamptz,
  approval_note text,
  UNIQUE(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,medication_a_id)
    REFERENCES public.pharmacy_medications(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,medication_b_id)
    REFERENCES public.pharmacy_medications(tenant_id,facility_id,id),
  CHECK(medication_a_id<medication_b_id),
  CHECK((status='DRAFT' AND approved_by IS NULL AND approved_at IS NULL AND approval_note IS NULL)
     OR (status IN ('APPROVED','RETIRED') AND approved_by IS NOT NULL AND approved_at IS NOT NULL
         AND approval_note IS NOT NULL AND length(trim(approval_note))>0))
);
CREATE UNIQUE INDEX pharmacy_one_approved_interaction_rule
  ON public.pharmacy_interaction_rules(tenant_id,facility_id,medication_a_id,medication_b_id) WHERE status='APPROVED';

CREATE TABLE public.pharmacy_dose_limits (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  medication_id uuid NOT NULL,
  dose_unit varchar(40) NOT NULL,
  max_single_dose numeric(12,4) NOT NULL CHECK(max_single_dose>0),
  max_daily_dose numeric(12,4) NOT NULL CHECK(max_daily_dose>0),
  clinical_note text NOT NULL CHECK(length(trim(clinical_note))>0),
  status text NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','APPROVED','RETIRED')),
  created_by uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  approved_by uuid REFERENCES public.app_users(id),
  approved_at timestamptz,
  approval_note text,
  UNIQUE(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,medication_id)
    REFERENCES public.pharmacy_medications(tenant_id,facility_id,id),
  CHECK(max_daily_dose>=max_single_dose),
  CHECK((status='DRAFT' AND approved_by IS NULL AND approved_at IS NULL AND approval_note IS NULL)
     OR (status IN ('APPROVED','RETIRED') AND approved_by IS NOT NULL AND approved_at IS NOT NULL
         AND approval_note IS NOT NULL AND length(trim(approval_note))>0))
);
CREATE UNIQUE INDEX pharmacy_one_approved_dose_limit
  ON public.pharmacy_dose_limits(tenant_id,facility_id,medication_id) WHERE status='APPROVED';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['pharmacy_formulary_rules','patient_medication_allergies',
    'pharmacy_interaction_rules','pharmacy_dose_limits'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY',t);
    EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY',t);
    EXECUTE format(
      'CREATE POLICY %I ON public.%I USING(tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK(tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid)',
      t||'_tenant_isolation',t);
  END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_governed_rule()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Pharmacy clinical rule history is retained' USING ERRCODE='42501'; END IF;
  IF TG_OP='INSERT' THEN
    IF NEW.status<>'DRAFT' THEN RAISE EXCEPTION 'New pharmacy clinical rules must begin as drafts' USING ERRCODE='23514'; END IF;
    RETURN NEW;
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM ROW(OLD.tenant_id,OLD.facility_id,OLD.created_by,OLD.created_at) THEN
    RAISE EXCEPTION 'Pharmacy rule provenance is immutable' USING ERRCODE='42501';
  END IF;
  IF TG_TABLE_NAME='pharmacy_formulary_rules' THEN
    IF ROW(NEW.medication_id,NEW.decision,NEW.clinical_note)
       IS DISTINCT FROM ROW(OLD.medication_id,OLD.decision,OLD.clinical_note) THEN
      RAISE EXCEPTION 'Formulary rule terms are immutable after draft creation' USING ERRCODE='42501';
    END IF;
  ELSIF TG_TABLE_NAME='pharmacy_interaction_rules' THEN
    IF ROW(NEW.medication_a_id,NEW.medication_b_id,NEW.severity,NEW.action,NEW.clinical_note)
       IS DISTINCT FROM ROW(OLD.medication_a_id,OLD.medication_b_id,OLD.severity,OLD.action,OLD.clinical_note) THEN
      RAISE EXCEPTION 'Interaction rule terms are immutable after draft creation' USING ERRCODE='42501';
    END IF;
  ELSIF TG_TABLE_NAME='pharmacy_dose_limits' THEN
    IF ROW(NEW.medication_id,NEW.dose_unit,NEW.max_single_dose,NEW.max_daily_dose,NEW.clinical_note)
       IS DISTINCT FROM ROW(OLD.medication_id,OLD.dose_unit,OLD.max_single_dose,OLD.max_daily_dose,OLD.clinical_note) THEN
      RAISE EXCEPTION 'Dose limit terms are immutable after draft creation' USING ERRCODE='42501';
    END IF;
  END IF;
  IF OLD.status='DRAFT' AND NEW.status='APPROVED' AND NEW.approved_by IS NOT NULL
     AND NEW.approved_by<>OLD.created_by AND NEW.approved_at IS NOT NULL
     AND NEW.approval_note IS NOT NULL AND length(trim(NEW.approval_note))>0 THEN RETURN NEW; END IF;
  IF OLD.status='APPROVED' AND NEW.status='RETIRED'
     AND NEW.approved_by=OLD.approved_by AND NEW.approved_at=OLD.approved_at
     AND NEW.approval_note=OLD.approval_note THEN RETURN NEW; END IF;
  RAISE EXCEPTION 'Invalid pharmacy clinical rule transition' USING ERRCODE='23514';
END $$;
CREATE TRIGGER pharmacy_formulary_rule_guard BEFORE INSERT OR UPDATE OR DELETE ON public.pharmacy_formulary_rules
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_governed_rule();
CREATE TRIGGER pharmacy_interaction_rule_guard BEFORE INSERT OR UPDATE OR DELETE ON public.pharmacy_interaction_rules
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_governed_rule();
CREATE TRIGGER pharmacy_dose_limit_guard BEFORE INSERT OR UPDATE OR DELETE ON public.pharmacy_dose_limits
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_governed_rule();

CREATE OR REPLACE FUNCTION public.medhub_guard_patient_medication_allergy()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Patient allergy history is retained' USING ERRCODE='42501'; END IF;
  IF TG_OP='INSERT' THEN
    IF NEW.status<>'ACTIVE' THEN RAISE EXCEPTION 'New allergy records must begin active' USING ERRCODE='23514'; END IF;
    RETURN NEW;
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.patient_id,NEW.medication_id,NEW.allergen_code,
         NEW.allergen_label,NEW.reaction,NEW.severity,NEW.recorded_by,NEW.recorded_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.patient_id,OLD.medication_id,OLD.allergen_code,
         OLD.allergen_label,OLD.reaction,OLD.severity,OLD.recorded_by,OLD.recorded_at) THEN
    RAISE EXCEPTION 'Recorded allergy facts are immutable' USING ERRCODE='42501';
  END IF;
  IF OLD.status='ACTIVE' AND NEW.status='RESOLVED' AND NEW.resolved_by IS NOT NULL
     AND NEW.resolved_at IS NOT NULL AND NEW.resolution_note IS NOT NULL
     AND length(trim(NEW.resolution_note))>0 THEN RETURN NEW; END IF;
  RAISE EXCEPTION 'Invalid patient allergy transition' USING ERRCODE='23514';
END $$;
CREATE TRIGGER patient_medication_allergy_guard
  BEFORE INSERT OR UPDATE OR DELETE ON public.patient_medication_allergies
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_patient_medication_allergy();

CREATE OR REPLACE FUNCTION public.medhub_guard_prescription_structured_dose()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF ROW(NEW.dose_amount,NEW.dose_unit,NEW.frequency_per_day,NEW.duration_days)
     IS DISTINCT FROM ROW(OLD.dose_amount,OLD.dose_unit,OLD.frequency_per_day,OLD.duration_days) THEN
    RAISE EXCEPTION 'Structured prescription dose and frequency are immutable' USING ERRCODE='42501';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pharmacy_prescription_dose_immutable
  BEFORE UPDATE OF dose_amount,dose_unit,frequency_per_day,duration_days ON public.pharmacy_prescriptions
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_prescription_structured_dose();

INSERT INTO public.permission_catalog(permission_key,description) VALUES
 ('pharmacy.safety.manage','Record medication allergies and manage governed pharmacy safety rules')
ON CONFLICT DO NOTHING;
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'pharmacy.safety.manage' FROM public.tenant_roles
WHERE role_key IN ('CLINICIAN','PHARMACIST','ORGANIZATION_OWNER')
ON CONFLICT DO NOTHING;
