-- Phase 3: canonical analyzer intake foundation.
-- Analyzer payloads are quarantined for human review; this migration never auto-verifies clinical results.
CREATE TABLE public.lab_analyzer_adapters (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  adapter_code varchar(80) NOT NULL,
  display_name varchar(180) NOT NULL,
  status text NOT NULL DEFAULT 'ENABLED' CHECK(status IN ('ENABLED','DISABLED')),
  created_by uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,adapter_code)
);

CREATE TABLE public.lab_analyzer_code_mappings (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  adapter_id uuid NOT NULL,
  external_test_code varchar(100) NOT NULL,
  catalog_version_id uuid NOT NULL,
  created_by uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,adapter_id,external_test_code),
  FOREIGN KEY(tenant_id,facility_id,adapter_id)
    REFERENCES public.lab_analyzer_adapters(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,catalog_version_id)
    REFERENCES public.lab_test_catalog_versions(tenant_id,facility_id,id)
);

CREATE TABLE public.lab_analyzer_messages (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  adapter_id uuid NOT NULL,
  external_message_id varchar(160) NOT NULL,
  specimen_reference varchar(160) NOT NULL,
  external_test_code varchar(100) NOT NULL,
  result_value text NOT NULL,
  result_unit varchar(40),
  observed_at timestamptz,
  case_id uuid,
  catalog_version_id uuid,
  status text NOT NULL DEFAULT 'REVIEW_REQUIRED'
    CHECK(status IN ('REVIEW_REQUIRED','READY_FOR_REVIEW','ACCEPTED','REJECTED')),
  review_note text,
  reviewed_by uuid REFERENCES public.app_users(id),
  reviewed_at timestamptz,
  received_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,adapter_id,external_message_id),
  FOREIGN KEY(tenant_id,facility_id,adapter_id)
    REFERENCES public.lab_analyzer_adapters(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,case_id)
    REFERENCES public.lab_cases(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,catalog_version_id)
    REFERENCES public.lab_test_catalog_versions(tenant_id,facility_id,id),
  CHECK((status IN ('REVIEW_REQUIRED','READY_FOR_REVIEW') AND reviewed_by IS NULL AND reviewed_at IS NULL AND review_note IS NULL)
     OR (status IN ('ACCEPTED','REJECTED') AND reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL
         AND review_note IS NOT NULL AND length(trim(review_note))>0))
);

CREATE INDEX lab_analyzer_message_review_queue
  ON public.lab_analyzer_messages(tenant_id,facility_id,status,received_at);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['lab_analyzer_adapters','lab_analyzer_code_mappings','lab_analyzer_messages'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY',t);
    EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY',t);
    EXECUTE format(
      'CREATE POLICY %I ON public.%I USING(tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK(tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid)',
      t||'_tenant_isolation',t);
  END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_analyzer_adapter()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN
    RAISE EXCEPTION 'Analyzer adapter provenance is retained' USING ERRCODE='42501';
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.adapter_code,NEW.display_name,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM ROW(OLD.tenant_id,OLD.facility_id,OLD.adapter_code,OLD.display_name,OLD.created_by,OLD.created_at) THEN
    RAISE EXCEPTION 'Analyzer adapter identity is immutable' USING ERRCODE='42501';
  END IF;
  IF OLD.status=NEW.status OR NOT (OLD.status='ENABLED' AND NEW.status='DISABLED') THEN
    RAISE EXCEPTION 'Invalid analyzer adapter transition' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER lab_analyzer_adapter_guard
  BEFORE UPDATE OR DELETE ON public.lab_analyzer_adapters
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_analyzer_adapter();

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_analyzer_mapping()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE adapter_status text; catalogue_status text;
BEGIN
  IF TG_OP<>'INSERT' THEN
    RAISE EXCEPTION 'Analyzer code mappings are immutable; create a new adapter mapping' USING ERRCODE='42501';
  END IF;
  SELECT status INTO adapter_status FROM public.lab_analyzer_adapters
   WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.adapter_id FOR SHARE;
  SELECT status INTO catalogue_status FROM public.lab_test_catalog_versions
   WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.catalog_version_id FOR SHARE;
  IF adapter_status<>'ENABLED' OR catalogue_status<>'APPROVED' THEN
    RAISE EXCEPTION 'Mappings require an enabled adapter and approved catalogue version' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER lab_analyzer_mapping_guard
  BEFORE INSERT OR UPDATE OR DELETE ON public.lab_analyzer_code_mappings
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_analyzer_mapping();

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_analyzer_message()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN
    RAISE EXCEPTION 'Analyzer message evidence is retained' USING ERRCODE='42501';
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.adapter_id,NEW.external_message_id,NEW.specimen_reference,
         NEW.external_test_code,NEW.result_value,NEW.result_unit,NEW.observed_at,NEW.received_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.adapter_id,OLD.external_message_id,OLD.specimen_reference,
         OLD.external_test_code,OLD.result_value,OLD.result_unit,OLD.observed_at,OLD.received_at) THEN
    RAISE EXCEPTION 'Analyzer message payload is immutable' USING ERRCODE='42501';
  END IF;
  IF OLD.status IN ('ACCEPTED','REJECTED') OR NEW.status NOT IN ('ACCEPTED','REJECTED')
     OR NEW.reviewed_by IS NULL OR NEW.reviewed_at IS NULL
     OR NEW.review_note IS NULL OR length(trim(NEW.review_note))=0 THEN
    RAISE EXCEPTION 'Analyzer messages require one terminal, reasoned review decision' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER lab_analyzer_message_guard
  BEFORE UPDATE OR DELETE ON public.lab_analyzer_messages
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_analyzer_message();

INSERT INTO public.permission_catalog(permission_key,description)
VALUES ('lab.integration.manage','Configure laboratory analyzer adapters and code mappings')
ON CONFLICT DO NOTHING;
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'lab.integration.manage' FROM public.tenant_roles WHERE role_key='LAB_VERIFIER'
ON CONFLICT DO NOTHING;
