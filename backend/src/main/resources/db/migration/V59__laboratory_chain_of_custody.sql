-- Phase 3 laboratory chain-of-custody provenance.
ALTER TABLE public.lab_cases
  ADD COLUMN collected_by uuid REFERENCES public.app_users(id),
  ADD COLUMN received_by uuid REFERENCES public.app_users(id),
  ADD COLUMN rejected_by uuid REFERENCES public.app_users(id),
  ADD COLUMN rejected_at timestamptz;

CREATE TABLE public.lab_specimen_events (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  case_id uuid NOT NULL,
  event_type text NOT NULL CHECK(event_type IN ('COLLECTED','RECEIVED','REJECTED')),
  specimen_reference text,
  reason text,
  actor_id uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,case_id,event_type),
  FOREIGN KEY(tenant_id,facility_id,case_id)
    REFERENCES public.lab_cases(tenant_id,facility_id,id),
  CHECK((event_type='COLLECTED' AND length(trim(coalesce(specimen_reference,'')))>0 AND reason IS NULL)
     OR (event_type='RECEIVED' AND length(trim(coalesce(specimen_reference,'')))>0 AND reason IS NULL)
     OR (event_type='REJECTED' AND length(trim(coalesce(reason,'')))>0))
);

ALTER TABLE public.lab_specimen_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.lab_specimen_events FORCE ROW LEVEL SECURITY;
CREATE POLICY lab_specimen_events_tenant_isolation ON public.lab_specimen_events
 USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
 WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_case()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN
    RAISE EXCEPTION 'Laboratory cases are retained for clinical traceability' USING ERRCODE='42501';
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.order_id,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM ROW(OLD.tenant_id,OLD.facility_id,OLD.order_id,OLD.created_by,OLD.created_at) THEN
    RAISE EXCEPTION 'Laboratory case identity is immutable' USING ERRCODE='42501';
  END IF;
  IF OLD.collected_by IS NOT NULL AND NEW.collected_by IS DISTINCT FROM OLD.collected_by
     OR OLD.collected_at IS NOT NULL AND NEW.collected_at IS DISTINCT FROM OLD.collected_at
     OR OLD.received_by IS NOT NULL AND NEW.received_by IS DISTINCT FROM OLD.received_by
     OR OLD.received_at IS NOT NULL AND NEW.received_at IS DISTINCT FROM OLD.received_at
     OR OLD.rejected_by IS NOT NULL AND NEW.rejected_by IS DISTINCT FROM OLD.rejected_by
     OR OLD.rejected_at IS NOT NULL AND NEW.rejected_at IS DISTINCT FROM OLD.rejected_at THEN
    RAISE EXCEPTION 'Specimen custody provenance is immutable' USING ERRCODE='42501';
  END IF;
  IF OLD.status IN ('FINAL','REJECTED') THEN
    RAISE EXCEPTION 'Final or rejected specimen lifecycle is closed' USING ERRCODE='23514';
  END IF;
  IF OLD.status='REQUESTED' AND NEW.status='COLLECTED' THEN
    IF NEW.specimen_reference IS NULL OR length(trim(NEW.specimen_reference))=0
       OR NEW.collected_at IS NULL OR NEW.collected_by IS NULL
       OR NEW.received_at IS NOT NULL OR NEW.received_by IS NOT NULL
       OR NEW.rejected_at IS NOT NULL OR NEW.rejected_by IS NOT NULL THEN
      RAISE EXCEPTION 'Collection reference, time and actor are required' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  IF OLD.status='COLLECTED' AND NEW.status='RECEIVED' THEN
    IF OLD.collected_by IS NULL OR NEW.received_at IS NULL OR NEW.received_by IS NULL
       OR NEW.specimen_reference IS DISTINCT FROM OLD.specimen_reference
       OR NEW.rejected_at IS NOT NULL OR NEW.rejected_by IS NOT NULL THEN
      RAISE EXCEPTION 'Receipt requires prior collection and a receiving actor' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  IF OLD.status IN ('COLLECTED','RECEIVED') AND NEW.status='REJECTED' THEN
    IF NEW.rejected_at IS NULL OR NEW.rejected_by IS NULL
       OR NEW.rejection_reason IS NULL OR length(trim(NEW.rejection_reason))=0
       OR NEW.specimen_reference IS DISTINCT FROM OLD.specimen_reference THEN
      RAISE EXCEPTION 'Rejection reason, time and actor are required' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  IF OLD.status='RECEIVED' AND NEW.status='FINAL' THEN
    IF OLD.received_by IS NULL OR OLD.received_at IS NULL
       OR NEW.specimen_reference IS DISTINCT FROM OLD.specimen_reference
       OR NEW.rejection_reason IS NOT NULL THEN
      RAISE EXCEPTION 'A received specimen is required before result finalization' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'Invalid laboratory specimen lifecycle transition' USING ERRCODE='23514';
END $$;

CREATE OR REPLACE FUNCTION public.medhub_record_lab_specimen_event()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status='REQUESTED' AND NEW.status='COLLECTED' THEN
    INSERT INTO public.lab_specimen_events(tenant_id,facility_id,case_id,event_type,specimen_reference,actor_id)
    VALUES(NEW.tenant_id,NEW.facility_id,NEW.id,'COLLECTED',NEW.specimen_reference,NEW.collected_by);
  ELSIF OLD.status='COLLECTED' AND NEW.status='RECEIVED' THEN
    INSERT INTO public.lab_specimen_events(tenant_id,facility_id,case_id,event_type,specimen_reference,actor_id)
    VALUES(NEW.tenant_id,NEW.facility_id,NEW.id,'RECEIVED',NEW.specimen_reference,NEW.received_by);
  ELSIF OLD.status IN ('COLLECTED','RECEIVED') AND NEW.status='REJECTED' THEN
    INSERT INTO public.lab_specimen_events(tenant_id,facility_id,case_id,event_type,specimen_reference,reason,actor_id)
    VALUES(NEW.tenant_id,NEW.facility_id,NEW.id,'REJECTED',NEW.specimen_reference,NEW.rejection_reason,NEW.rejected_by);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_lab_specimen_custody_event
AFTER UPDATE OF status ON public.lab_cases
FOR EACH ROW EXECUTE FUNCTION public.medhub_record_lab_specimen_event();

CREATE OR REPLACE FUNCTION public.medhub_reject_lab_specimen_event_mutation()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'Specimen chain-of-custody events are append-only' USING ERRCODE='42501';
END $$;
CREATE TRIGGER trg_lab_specimen_event_immutable
BEFORE UPDATE OR DELETE ON public.lab_specimen_events
FOR EACH ROW EXECUTE FUNCTION public.medhub_reject_lab_specimen_event_mutation();
