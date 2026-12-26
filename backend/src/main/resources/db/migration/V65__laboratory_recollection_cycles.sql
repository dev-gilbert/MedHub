-- Phase 3: allow a rejected specimen to be recollected without erasing its history.
ALTER TABLE public.lab_specimen_events
  DROP CONSTRAINT IF EXISTS lab_specimen_events_tenant_id_facility_id_case_id_event_type_key,
  DROP CONSTRAINT IF EXISTS lab_specimen_events_event_type_check;

ALTER TABLE public.lab_specimen_events ADD COLUMN sequence_number integer;
WITH ranked AS (
  SELECT id,row_number() OVER(PARTITION BY tenant_id,facility_id,case_id ORDER BY created_at,id)::integer AS seq
  FROM public.lab_specimen_events
)
UPDATE public.lab_specimen_events e SET sequence_number=ranked.seq
FROM ranked WHERE ranked.id=e.id;
ALTER TABLE public.lab_specimen_events
  ALTER COLUMN sequence_number SET NOT NULL,
  ADD CONSTRAINT lab_specimen_event_type_check
    CHECK(event_type IN ('COLLECTED','RECEIVED','REJECTED','RECOLLECTED')),
  ADD CONSTRAINT lab_specimen_event_sequence_unique
    UNIQUE(tenant_id,facility_id,case_id,sequence_number),
  DROP CONSTRAINT IF EXISTS lab_specimen_events_check;

ALTER TABLE public.lab_specimen_events
  ADD CONSTRAINT lab_specimen_events_check
  CHECK((event_type IN ('COLLECTED','RECEIVED','RECOLLECTED') AND length(trim(coalesce(specimen_reference,'')))>0 AND reason IS NULL)
     OR (event_type='REJECTED' AND length(trim(coalesce(reason,'')))>0));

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

  IF OLD.status='REJECTED' AND NEW.status='COLLECTED' THEN
    IF NEW.specimen_reference IS NULL OR length(trim(NEW.specimen_reference))=0
       OR NEW.specimen_reference=OLD.specimen_reference
       OR NEW.collected_at IS NULL OR NEW.collected_by IS NULL
       OR NEW.collected_at<=OLD.rejected_at
       OR NEW.received_at IS NOT NULL OR NEW.received_by IS NOT NULL
       OR NEW.rejected_at IS NOT NULL OR NEW.rejected_by IS NOT NULL
       OR NEW.rejection_reason IS NOT NULL
       OR EXISTS(SELECT 1 FROM public.lab_results r WHERE r.tenant_id=OLD.tenant_id AND r.facility_id=OLD.facility_id AND r.case_id=OLD.id) THEN
      RAISE EXCEPTION 'Recollection requires a new specimen reference, actor and collection time' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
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
    RAISE EXCEPTION 'Final specimen lifecycle is closed; rejected specimens require explicit recollection' USING ERRCODE='23514';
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
DECLARE next_sequence integer;
BEGIN
  SELECT coalesce(max(sequence_number),0)+1 INTO next_sequence
  FROM public.lab_specimen_events
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND case_id=NEW.id;

  IF OLD.status='REQUESTED' AND NEW.status='COLLECTED' THEN
    INSERT INTO public.lab_specimen_events(tenant_id,facility_id,case_id,event_type,sequence_number,specimen_reference,actor_id)
    VALUES(NEW.tenant_id,NEW.facility_id,NEW.id,'COLLECTED',next_sequence,NEW.specimen_reference,NEW.collected_by);
  ELSIF OLD.status='REJECTED' AND NEW.status='COLLECTED' THEN
    INSERT INTO public.lab_specimen_events(tenant_id,facility_id,case_id,event_type,sequence_number,specimen_reference,actor_id)
    VALUES(NEW.tenant_id,NEW.facility_id,NEW.id,'RECOLLECTED',next_sequence,NEW.specimen_reference,NEW.collected_by);
  ELSIF OLD.status='COLLECTED' AND NEW.status='RECEIVED' THEN
    INSERT INTO public.lab_specimen_events(tenant_id,facility_id,case_id,event_type,sequence_number,specimen_reference,actor_id)
    VALUES(NEW.tenant_id,NEW.facility_id,NEW.id,'RECEIVED',next_sequence,NEW.specimen_reference,NEW.received_by);
  ELSIF OLD.status IN ('COLLECTED','RECEIVED') AND NEW.status='REJECTED' THEN
    INSERT INTO public.lab_specimen_events(tenant_id,facility_id,case_id,event_type,sequence_number,specimen_reference,reason,actor_id)
    VALUES(NEW.tenant_id,NEW.facility_id,NEW.id,'REJECTED',next_sequence,NEW.specimen_reference,NEW.rejection_reason,NEW.rejected_by);
  END IF;
  RETURN NEW;
END $$;
