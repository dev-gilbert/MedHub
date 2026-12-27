-- Phase 3 diagnostics: versioned, independently approved laboratory test definitions.
CREATE TABLE public.lab_test_catalog_versions (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  service_id UUID NOT NULL,
  service_version_id UUID NOT NULL,
  version_number INTEGER NOT NULL CHECK(version_number>0),
  test_code VARCHAR(80) NOT NULL,
  display_name VARCHAR(200) NOT NULL,
  specimen_type VARCHAR(80) NOT NULL,
  result_type TEXT NOT NULL CHECK(result_type IN ('NUMERIC','TEXT','QUALITATIVE')),
  unit VARCHAR(40),
  reference_range_text TEXT,
  reference_low NUMERIC(16,4),
  reference_high NUMERIC(16,4),
  critical_low NUMERIC(16,4),
  critical_high NUMERIC(16,4),
  effective_from DATE NOT NULL DEFAULT current_date,
  effective_to DATE,
  status TEXT NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','APPROVED','RETIRED')),
  created_by UUID NOT NULL REFERENCES public.app_users(id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  approved_by UUID REFERENCES public.app_users(id),
  approved_at TIMESTAMPTZ,
  approval_note TEXT,
  retired_by UUID REFERENCES public.app_users(id),
  retired_at TIMESTAMPTZ,
  retirement_note TEXT,
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,service_id,version_number),
  FOREIGN KEY(tenant_id,facility_id,service_id)
    REFERENCES public.service_catalog(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,service_id,service_version_id)
    REFERENCES public.service_catalog_versions(tenant_id,facility_id,service_id,id),
  CHECK(result_type<>'NUMERIC' OR (unit IS NOT NULL AND length(trim(unit))>0)),
  CHECK(reference_low IS NULL OR reference_high IS NULL OR reference_low<=reference_high),
  CHECK(critical_low IS NULL OR critical_high IS NULL OR critical_low<=critical_high),
  CHECK(effective_to IS NULL OR effective_to>=effective_from),
  CHECK(
    (status='DRAFT' AND approved_by IS NULL AND approved_at IS NULL AND approval_note IS NULL
      AND retired_by IS NULL AND retired_at IS NULL AND retirement_note IS NULL)
    OR
    (status='APPROVED' AND approved_by IS NOT NULL AND approved_at IS NOT NULL
      AND approval_note IS NOT NULL AND length(trim(approval_note))>0
      AND retired_by IS NULL AND retired_at IS NULL AND retirement_note IS NULL)
    OR
    (status='RETIRED' AND approved_by IS NOT NULL AND approved_at IS NOT NULL
      AND approval_note IS NOT NULL AND length(trim(approval_note))>0
      AND retired_by IS NOT NULL AND retired_at IS NOT NULL
      AND retirement_note IS NOT NULL AND length(trim(retirement_note))>0)
  )
);

CREATE UNIQUE INDEX lab_one_approved_catalog_version_per_service
  ON public.lab_test_catalog_versions(tenant_id,facility_id,service_id)
  WHERE status='APPROVED';
CREATE INDEX lab_catalog_service_history
  ON public.lab_test_catalog_versions(tenant_id,facility_id,service_id,version_number DESC);

ALTER TABLE public.lab_test_catalog_versions ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.lab_test_catalog_versions FORCE ROW LEVEL SECURITY;
CREATE POLICY lab_test_catalog_tenant_isolation
  ON public.lab_test_catalog_versions
  USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
  WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

ALTER TABLE public.lab_cases ADD COLUMN catalog_version_id UUID;
ALTER TABLE public.lab_cases
  ADD CONSTRAINT fk_lab_case_catalog_version
  FOREIGN KEY(tenant_id,facility_id,catalog_version_id)
  REFERENCES public.lab_test_catalog_versions(tenant_id,facility_id,id);

ALTER TABLE public.lab_drafts
  ADD COLUMN result_numeric NUMERIC(16,4),
  ADD COLUMN result_unit VARCHAR(40),
  ADD COLUMN reference_range_snapshot TEXT,
  ADD COLUMN result_flag TEXT NOT NULL DEFAULT 'UNSPECIFIED'
    CHECK(result_flag IN ('NORMAL','LOW','HIGH','CRITICAL_LOW','CRITICAL_HIGH','CRITICAL','UNSPECIFIED'));

ALTER TABLE public.lab_results
  ADD COLUMN result_numeric NUMERIC(16,4),
  ADD COLUMN result_unit VARCHAR(40),
  ADD COLUMN reference_range_snapshot TEXT,
  ADD COLUMN result_flag TEXT NOT NULL DEFAULT 'UNSPECIFIED'
    CHECK(result_flag IN ('NORMAL','LOW','HIGH','CRITICAL_LOW','CRITICAL_HIGH','CRITICAL','UNSPECIFIED'));

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_test_catalog_version()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN
    RAISE EXCEPTION 'Laboratory catalogue versions are retained for clinical provenance' USING ERRCODE='42501';
  END IF;
  IF TG_OP='INSERT' THEN
    IF NEW.status<>'DRAFT' OR NEW.approved_by IS NOT NULL OR NEW.retired_by IS NOT NULL THEN
      RAISE EXCEPTION 'New laboratory catalogue versions must begin as drafts' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.service_id,NEW.service_version_id,NEW.version_number,
         NEW.test_code,NEW.display_name,NEW.specimen_type,NEW.result_type,NEW.unit,NEW.reference_range_text,
         NEW.reference_low,NEW.reference_high,NEW.critical_low,NEW.critical_high,NEW.effective_from,
         NEW.effective_to,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.service_id,OLD.service_version_id,OLD.version_number,
         OLD.test_code,OLD.display_name,OLD.specimen_type,OLD.result_type,OLD.unit,OLD.reference_range_text,
         OLD.reference_low,OLD.reference_high,OLD.critical_low,OLD.critical_high,OLD.effective_from,
         OLD.effective_to,OLD.created_by,OLD.created_at) THEN
    RAISE EXCEPTION 'Laboratory catalogue content is immutable; create a new version' USING ERRCODE='42501';
  END IF;
  IF OLD.status='DRAFT' AND NEW.status='APPROVED' THEN
    IF NEW.approved_by IS NULL OR NEW.approved_by=OLD.created_by OR NEW.approved_at IS NULL
       OR NEW.approval_note IS NULL OR length(trim(NEW.approval_note))=0
       OR NEW.retired_by IS NOT NULL OR NEW.retired_at IS NOT NULL THEN
      RAISE EXCEPTION 'Independent clinical approval is required for a laboratory catalogue version' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  IF OLD.status='APPROVED' AND NEW.status='RETIRED' THEN
    IF NEW.approved_by IS DISTINCT FROM OLD.approved_by OR NEW.approved_at IS DISTINCT FROM OLD.approved_at
       OR NEW.approval_note IS DISTINCT FROM OLD.approval_note
       OR NEW.retired_by IS NULL OR NEW.retired_at IS NULL
       OR NEW.retirement_note IS NULL OR length(trim(NEW.retirement_note))=0 THEN
      RAISE EXCEPTION 'Retiring a laboratory catalogue version requires a reason' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'Invalid laboratory catalogue version transition' USING ERRCODE='23514';
END $$;

CREATE TRIGGER lab_test_catalog_version_guard
  BEFORE INSERT OR UPDATE OR DELETE ON public.lab_test_catalog_versions
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_test_catalog_version();

CREATE OR REPLACE FUNCTION public.medhub_protect_lab_case_catalog_version()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.catalog_version_id IS DISTINCT FROM OLD.catalog_version_id THEN
    RAISE EXCEPTION 'A laboratory case catalogue version is immutable' USING ERRCODE='42501';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER lab_case_catalog_version_immutable
  BEFORE UPDATE OF catalog_version_id ON public.lab_cases
  FOR EACH ROW EXECUTE FUNCTION public.medhub_protect_lab_case_catalog_version();

INSERT INTO public.permission_catalog(permission_key,description)
VALUES
 ('lab.catalog.manage','Create draft laboratory test catalogue versions'),
 ('lab.catalog.approve','Approve and retire laboratory test catalogue versions')
ON CONFLICT DO NOTHING;

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'lab.catalog.manage' FROM public.tenant_roles WHERE role_key='LAB_TECHNICIAN'
ON CONFLICT DO NOTHING;
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'lab.catalog.approve' FROM public.tenant_roles WHERE role_key='LAB_VERIFIER'
ON CONFLICT DO NOTHING;
