-- Phase 3 diagnostics: versioned laboratory panels and independently approved unit conversions.
CREATE TABLE public.lab_test_panels (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  panel_code varchar(80) NOT NULL,
  version_number integer NOT NULL CHECK(version_number>0),
  display_name varchar(180) NOT NULL,
  status text NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','APPROVED','RETIRED')),
  created_by uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  approved_by uuid REFERENCES public.app_users(id),
  approved_at timestamptz,
  approval_note text,
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,panel_code,version_number),
  CHECK((status='DRAFT' AND approved_by IS NULL AND approved_at IS NULL AND approval_note IS NULL)
     OR (status IN ('APPROVED','RETIRED') AND approved_by IS NOT NULL AND approved_at IS NOT NULL
         AND approval_note IS NOT NULL AND length(trim(approval_note))>0))
);
CREATE UNIQUE INDEX lab_one_active_panel_version
  ON public.lab_test_panels(tenant_id,facility_id,panel_code) WHERE status='APPROVED';

CREATE TABLE public.lab_test_panel_items (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  panel_id uuid NOT NULL,
  catalog_version_id uuid NOT NULL,
  display_order integer NOT NULL CHECK(display_order>0),
  required boolean NOT NULL DEFAULT true,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,panel_id,catalog_version_id),
  UNIQUE(tenant_id,facility_id,panel_id,display_order),
  FOREIGN KEY(tenant_id,facility_id,panel_id)
    REFERENCES public.lab_test_panels(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,catalog_version_id)
    REFERENCES public.lab_test_catalog_versions(tenant_id,facility_id,id)
);

CREATE TABLE public.lab_unit_conversions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  catalog_version_id uuid NOT NULL,
  from_unit varchar(40) NOT NULL,
  to_unit varchar(40) NOT NULL,
  multiplier numeric(24,12) NOT NULL CHECK(multiplier>0),
  offset_value numeric(24,12) NOT NULL DEFAULT 0,
  status text NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','APPROVED')),
  created_by uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  approved_by uuid REFERENCES public.app_users(id),
  approved_at timestamptz,
  approval_note text,
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,catalog_version_id,from_unit,to_unit),
  FOREIGN KEY(tenant_id,facility_id,catalog_version_id)
    REFERENCES public.lab_test_catalog_versions(tenant_id,facility_id,id),
  CHECK(from_unit<>to_unit),
  CHECK((status='DRAFT' AND approved_by IS NULL AND approved_at IS NULL AND approval_note IS NULL)
     OR (status='APPROVED' AND approved_by IS NOT NULL AND approved_at IS NOT NULL
         AND approval_note IS NOT NULL AND length(trim(approval_note))>0))
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['lab_test_panels','lab_test_panel_items','lab_unit_conversions'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY',t);
    EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY',t);
    EXECUTE format(
      'CREATE POLICY %I ON public.%I USING(tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK(tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid)',
      t||'_tenant_isolation',t);
  END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_panel()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Laboratory panel history is retained' USING ERRCODE='42501'; END IF;
  IF TG_OP='INSERT' THEN
    IF NEW.status<>'DRAFT' THEN RAISE EXCEPTION 'New panels must begin as drafts' USING ERRCODE='23514'; END IF;
    RETURN NEW;
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.panel_code,NEW.version_number,NEW.display_name,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM ROW(OLD.tenant_id,OLD.facility_id,OLD.panel_code,OLD.version_number,OLD.display_name,OLD.created_by,OLD.created_at) THEN
    RAISE EXCEPTION 'Panel content is immutable; create a new version' USING ERRCODE='42501';
  END IF;
  IF OLD.status='DRAFT' AND NEW.status='APPROVED' AND NEW.approved_by IS NOT NULL
     AND NEW.approved_by<>OLD.created_by AND NEW.approved_at IS NOT NULL
     AND NEW.approval_note IS NOT NULL AND length(trim(NEW.approval_note))>0 THEN RETURN NEW; END IF;
  IF OLD.status='APPROVED' AND NEW.status='RETIRED'
     AND NEW.approved_by=OLD.approved_by AND NEW.approved_at=OLD.approved_at
     AND NEW.approval_note=OLD.approval_note THEN RETURN NEW; END IF;
  RAISE EXCEPTION 'Invalid laboratory panel lifecycle transition' USING ERRCODE='23514';
END $$;
CREATE TRIGGER lab_test_panel_guard BEFORE INSERT OR UPDATE OR DELETE ON public.lab_test_panels
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_panel();

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_panel_item()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE panel_status text; catalogue_status text;
BEGIN
  IF TG_OP<>'INSERT' THEN RAISE EXCEPTION 'Panel items are immutable after creation' USING ERRCODE='42501'; END IF;
  SELECT status INTO panel_status FROM public.lab_test_panels
   WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.panel_id FOR SHARE;
  SELECT status INTO catalogue_status FROM public.lab_test_catalog_versions
   WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.catalog_version_id FOR SHARE;
  IF panel_status<>'DRAFT' OR catalogue_status<>'APPROVED' THEN
    RAISE EXCEPTION 'Panel items require a draft panel and approved test catalogue versions' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER lab_test_panel_item_guard BEFORE INSERT OR UPDATE OR DELETE ON public.lab_test_panel_items
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_panel_item();

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_unit_conversion()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE catalogue_status text; catalogue_type text; catalogue_unit text;
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Unit conversion provenance is retained' USING ERRCODE='42501'; END IF;
  IF TG_OP='INSERT' THEN
    IF NEW.status<>'DRAFT' THEN RAISE EXCEPTION 'New conversions must begin as drafts' USING ERRCODE='23514'; END IF;
    SELECT status,result_type,unit INTO catalogue_status,catalogue_type,catalogue_unit
      FROM public.lab_test_catalog_versions
     WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.catalog_version_id FOR SHARE;
    IF catalogue_status<>'APPROVED' OR catalogue_type<>'NUMERIC' OR catalogue_unit<>NEW.to_unit THEN
      RAISE EXCEPTION 'Conversion target must match an approved numeric test catalogue unit' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.catalog_version_id,NEW.from_unit,NEW.to_unit,
         NEW.multiplier,NEW.offset_value,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.catalog_version_id,OLD.from_unit,OLD.to_unit,
         OLD.multiplier,OLD.offset_value,OLD.created_by,OLD.created_at) THEN
    RAISE EXCEPTION 'Unit conversion terms are immutable' USING ERRCODE='42501';
  END IF;
  IF OLD.status='DRAFT' AND NEW.status='APPROVED' AND NEW.approved_by IS NOT NULL
     AND NEW.approved_by<>OLD.created_by AND NEW.approved_at IS NOT NULL
     AND NEW.approval_note IS NOT NULL AND length(trim(NEW.approval_note))>0 THEN RETURN NEW; END IF;
  RAISE EXCEPTION 'Invalid unit conversion lifecycle transition' USING ERRCODE='23514';
END $$;
CREATE TRIGGER lab_unit_conversion_guard BEFORE INSERT OR UPDATE OR DELETE ON public.lab_unit_conversions
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_unit_conversion();
