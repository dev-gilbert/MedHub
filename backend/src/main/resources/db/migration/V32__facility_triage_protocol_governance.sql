-- Clinical governance: triage protocols must be approved before use.
-- MedHub stores clinician-assigned acuity; it does not calculate or recommend it.

INSERT INTO public.permission_catalog(permission_key,description) VALUES
 ('triage.protocol.read','Read facility-approved triage protocols'),
 ('triage.protocol.manage','Draft and maintain facility triage protocols'),
 ('triage.protocol.approve','Approve or retire facility triage protocols')
ON CONFLICT(permission_key) DO NOTHING;

CREATE TABLE public.facility_triage_protocols (
  id UUID NOT NULL DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  protocol_code VARCHAR(60) NOT NULL,
  protocol_version VARCHAR(40) NOT NULL,
  display_name VARCHAR(180) NOT NULL,
  acuity_codes JSONB NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
  effective_from DATE NOT NULL,
  effective_until DATE,
  change_reason VARCHAR(2000) NOT NULL,
  created_by UUID NOT NULL REFERENCES public.app_users(id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  approved_by UUID REFERENCES public.app_users(id),
  approved_at TIMESTAMPTZ,
  retired_by UUID REFERENCES public.app_users(id),
  retired_at TIMESTAMPTZ,
  retirement_reason VARCHAR(2000),
  PRIMARY KEY(tenant_id,id),
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,protocol_code,protocol_version),
  FOREIGN KEY(tenant_id,facility_id) REFERENCES public.facilities(tenant_id,id),
  CONSTRAINT ck_triage_protocol_status CHECK(status IN ('DRAFT','APPROVED','RETIRED')),
  CONSTRAINT ck_triage_protocol_acuity_codes CHECK(
    jsonb_typeof(acuity_codes)='array'
    AND jsonb_array_length(acuity_codes) BETWEEN 1 AND 20
  ),
  CONSTRAINT ck_triage_protocol_dates CHECK(effective_until IS NULL OR effective_until>=effective_from),
  CONSTRAINT ck_triage_protocol_approval_pair CHECK((approved_by IS NULL)=(approved_at IS NULL)),
  CONSTRAINT ck_triage_protocol_retirement_pair CHECK((retired_by IS NULL)=(retired_at IS NULL)),
  CONSTRAINT ck_triage_protocol_retirement_reason CHECK((retired_at IS NULL)=(retirement_reason IS NULL))
);

ALTER TABLE public.facility_triage_protocols ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.facility_triage_protocols FORCE ROW LEVEL SECURITY;
CREATE POLICY facility_triage_protocols_tenant_isolation ON public.facility_triage_protocols
 USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
 WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE FUNCTION public.medhub_guard_triage_protocol_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='INSERT' THEN
    IF NEW.status<>'DRAFT' OR NEW.approved_by IS NOT NULL OR NEW.approved_at IS NOT NULL
       OR NEW.retired_by IS NOT NULL OR NEW.retired_at IS NOT NULL THEN
      RAISE EXCEPTION 'Triage protocols must be created as unapproved drafts';
    END IF;
    RETURN NEW;
  END IF;

  IF OLD.status='DRAFT' AND NEW.status='APPROVED' THEN
    IF NEW.approved_by IS NULL OR NEW.approved_at IS NULL OR NEW.approved_by=OLD.created_by THEN
      RAISE EXCEPTION 'A different authorized clinical governance user must approve a triage protocol';
    END IF;
    IF NEW.tenant_id IS DISTINCT FROM OLD.tenant_id OR NEW.facility_id IS DISTINCT FROM OLD.facility_id
       OR NEW.protocol_code IS DISTINCT FROM OLD.protocol_code
       OR NEW.protocol_version IS DISTINCT FROM OLD.protocol_version
       OR NEW.display_name IS DISTINCT FROM OLD.display_name
       OR NEW.acuity_codes IS DISTINCT FROM OLD.acuity_codes
       OR NEW.effective_from IS DISTINCT FROM OLD.effective_from
       OR NEW.effective_until IS DISTINCT FROM OLD.effective_until
       OR NEW.change_reason IS DISTINCT FROM OLD.change_reason
       OR NEW.created_by IS DISTINCT FROM OLD.created_by
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
      RAISE EXCEPTION 'A protocol cannot be edited in the same operation that approves it';
    END IF;
    RETURN NEW;
  END IF;

  IF OLD.status='APPROVED' AND NEW.status='RETIRED' THEN
    IF NEW.retired_by IS NULL OR NEW.retired_at IS NULL OR
       NEW.retirement_reason IS NULL OR length(btrim(NEW.retirement_reason))<5 THEN
      RAISE EXCEPTION 'Retiring an approved triage protocol requires an actor and reason';
    END IF;
    IF NEW.tenant_id IS DISTINCT FROM OLD.tenant_id OR NEW.facility_id IS DISTINCT FROM OLD.facility_id
       OR NEW.protocol_code IS DISTINCT FROM OLD.protocol_code
       OR NEW.protocol_version IS DISTINCT FROM OLD.protocol_version
       OR NEW.display_name IS DISTINCT FROM OLD.display_name
       OR NEW.acuity_codes IS DISTINCT FROM OLD.acuity_codes
       OR NEW.effective_from IS DISTINCT FROM OLD.effective_from
       OR NEW.effective_until IS DISTINCT FROM OLD.effective_until
       OR NEW.change_reason IS DISTINCT FROM OLD.change_reason
       OR NEW.created_by IS DISTINCT FROM OLD.created_by
       OR NEW.created_at IS DISTINCT FROM OLD.created_at
       OR NEW.approved_by IS DISTINCT FROM OLD.approved_by
       OR NEW.approved_at IS DISTINCT FROM OLD.approved_at THEN
      RAISE EXCEPTION 'An approved protocol definition is immutable';
    END IF;
    RETURN NEW;
  END IF;

  IF OLD.status='DRAFT' AND NEW.status='DRAFT' THEN
    IF NEW.approved_by IS NOT NULL OR NEW.approved_at IS NOT NULL OR
       NEW.retired_by IS NOT NULL OR NEW.retired_at IS NOT NULL THEN
      RAISE EXCEPTION 'Draft protocol cannot carry approval or retirement metadata';
    END IF;
    RETURN NEW;
  END IF;

  RAISE EXCEPTION 'Invalid triage protocol transition: % -> %',OLD.status,NEW.status;
END $$;

CREATE TRIGGER trg_guard_triage_protocol_mutation
BEFORE INSERT OR UPDATE ON public.facility_triage_protocols
FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_triage_protocol_mutation();

-- Dedicated facility-scoped clinical governance template. It has no blanket
-- patient/encounter/order permissions; it only governs triage protocol lifecycle.
CREATE FUNCTION public.medhub_seed_triage_governance_role() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.role_key='ORGANIZATION_OWNER' THEN
    INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
    VALUES(NEW.tenant_id,'CLINICAL_GOVERNANCE','Clinical Governance Lead',
      'Approves facility clinical protocols and their lifecycle.','FACILITY',TRUE,TRUE)
    ON CONFLICT(tenant_id,role_key) DO NOTHING;
  ELSIF NEW.role_key='CLINICAL_GOVERNANCE' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key
      FROM unnest(ARRAY['triage.protocol.read','triage.protocol.manage','triage.protocol.approve']::TEXT[]) p(permission_key)
    ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key IN ('TRIAGE_NURSE','CLINICIAN') THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,'triage.protocol.read'
    ON CONFLICT DO NOTHING;
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_seed_triage_governance_role
AFTER INSERT ON public.tenant_roles
FOR EACH ROW EXECUTE FUNCTION public.medhub_seed_triage_governance_role();

INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
SELECT DISTINCT tenant_id,'CLINICAL_GOVERNANCE','Clinical Governance Lead',
  'Approves facility clinical protocols and their lifecycle.','FACILITY',TRUE,TRUE
FROM public.tenant_roles WHERE role_key='ORGANIZATION_OWNER'
ON CONFLICT(tenant_id,role_key) DO NOTHING;

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT r.tenant_id,r.id,p.permission_key
  FROM public.tenant_roles r
 CROSS JOIN unnest(ARRAY['triage.protocol.read','triage.protocol.manage','triage.protocol.approve']::TEXT[]) p(permission_key)
 WHERE r.role_key='CLINICAL_GOVERNANCE'
ON CONFLICT DO NOTHING;

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT r.tenant_id,r.id,'triage.protocol.read'
  FROM public.tenant_roles r
 WHERE r.role_key IN ('TRIAGE_NURSE','CLINICIAN')
ON CONFLICT DO NOTHING;
