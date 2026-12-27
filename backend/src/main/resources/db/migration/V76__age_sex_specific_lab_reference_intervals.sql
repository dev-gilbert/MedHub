-- Phase 3 diagnostics: age/sex-specific reference intervals are versioned with the test catalogue.
CREATE TABLE public.lab_test_reference_intervals (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  catalog_version_id UUID NOT NULL,
  sex_code TEXT NOT NULL CHECK(sex_code IN ('ANY','MALE','FEMALE','UNKNOWN')),
  age_min_days INTEGER NOT NULL DEFAULT 0 CHECK(age_min_days>=0),
  age_max_days INTEGER,
  unit VARCHAR(40) NOT NULL,
  reference_range_text TEXT,
  reference_low NUMERIC(16,4),
  reference_high NUMERIC(16,4),
  critical_low NUMERIC(16,4),
  critical_high NUMERIC(16,4),
  created_by UUID NOT NULL REFERENCES public.app_users(id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,catalog_version_id)
    REFERENCES public.lab_test_catalog_versions(tenant_id,facility_id,id),
  CHECK(age_max_days IS NULL OR age_max_days>age_min_days),
  CHECK(reference_low IS NULL OR reference_high IS NULL OR reference_low<=reference_high),
  CHECK(critical_low IS NULL OR critical_high IS NULL OR critical_low<=critical_high)
);

CREATE INDEX lab_reference_interval_lookup
  ON public.lab_test_reference_intervals(tenant_id,facility_id,catalog_version_id,sex_code,age_min_days DESC);

ALTER TABLE public.lab_test_reference_intervals ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.lab_test_reference_intervals FORCE ROW LEVEL SECURITY;
CREATE POLICY lab_reference_interval_tenant_isolation
  ON public.lab_test_reference_intervals
  USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
  WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_reference_interval()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE parent_status TEXT; parent_unit TEXT; parent_result_type TEXT;
BEGIN
  SELECT status,unit,result_type INTO parent_status,parent_unit,parent_result_type
    FROM public.lab_test_catalog_versions
   WHERE tenant_id=COALESCE(NEW.tenant_id,OLD.tenant_id)
     AND facility_id=COALESCE(NEW.facility_id,OLD.facility_id)
     AND id=COALESCE(NEW.catalog_version_id,OLD.catalog_version_id)
   FOR SHARE;
  IF parent_status IS NULL THEN
    RAISE EXCEPTION 'Laboratory catalogue version not found' USING ERRCODE='23503';
  END IF;
  IF parent_status<>'DRAFT' THEN
    RAISE EXCEPTION 'Reference intervals may only change while the catalogue version is a draft' USING ERRCODE='42501';
  END IF;
  IF TG_OP='DELETE' THEN RETURN OLD; END IF;
  IF parent_result_type<>'NUMERIC' OR NEW.unit IS DISTINCT FROM parent_unit THEN
    RAISE EXCEPTION 'Reference interval unit and result type must match the numeric catalogue version' USING ERRCODE='23514';
  END IF;
  IF EXISTS(
    SELECT 1 FROM public.lab_test_reference_intervals i
     WHERE i.tenant_id=NEW.tenant_id AND i.facility_id=NEW.facility_id
       AND i.catalog_version_id=NEW.catalog_version_id AND i.sex_code=NEW.sex_code
       AND i.id<>NEW.id
       AND i.age_min_days<COALESCE(NEW.age_max_days,2147483647)
       AND NEW.age_min_days<COALESCE(i.age_max_days,2147483647)
  ) THEN
    RAISE EXCEPTION 'Reference intervals for the same sex cannot overlap' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER lab_reference_interval_guard
  BEFORE INSERT OR UPDATE OR DELETE ON public.lab_test_reference_intervals
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_reference_interval();

ALTER TABLE public.lab_drafts
  ADD COLUMN reference_interval_id UUID,
  ADD COLUMN reference_low_snapshot NUMERIC(16,4),
  ADD COLUMN reference_high_snapshot NUMERIC(16,4),
  ADD COLUMN critical_low_snapshot NUMERIC(16,4),
  ADD COLUMN critical_high_snapshot NUMERIC(16,4);

ALTER TABLE public.lab_results
  ADD COLUMN reference_interval_id UUID,
  ADD COLUMN reference_low_snapshot NUMERIC(16,4),
  ADD COLUMN reference_high_snapshot NUMERIC(16,4),
  ADD COLUMN critical_low_snapshot NUMERIC(16,4),
  ADD COLUMN critical_high_snapshot NUMERIC(16,4);

ALTER TABLE public.lab_drafts
  ADD CONSTRAINT fk_lab_draft_reference_interval
  FOREIGN KEY(tenant_id,facility_id,reference_interval_id)
  REFERENCES public.lab_test_reference_intervals(tenant_id,facility_id,id);

ALTER TABLE public.lab_results
  ADD CONSTRAINT fk_lab_result_reference_interval
  FOREIGN KEY(tenant_id,facility_id,reference_interval_id)
  REFERENCES public.lab_test_reference_intervals(tenant_id,facility_id,id);
