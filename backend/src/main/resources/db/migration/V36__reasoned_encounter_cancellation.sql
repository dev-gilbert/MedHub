-- Reasoned encounter cancellation with actor attribution and linked-work
-- synchronization. Completed encounters remain immutable clinical history.
ALTER TABLE public.encounters
  ADD COLUMN cancellation_reason VARCHAR(2000),
  ADD COLUMN cancelled_by UUID REFERENCES public.app_users(id),
  ADD COLUMN cancelled_at TIMESTAMPTZ;

UPDATE public.encounters
   SET cancellation_reason='LEGACY_CANCELLATION_REASON_NOT_RECORDED',
       cancelled_by=created_by,cancelled_at=coalesce(ended_at,started_at)
 WHERE status='CANCELLED';

ALTER TABLE public.encounters
  ADD CONSTRAINT ck_encounter_cancellation_metadata CHECK(
    (status='CANCELLED' AND cancellation_reason IS NOT NULL
      AND length(btrim(cancellation_reason))>=5 AND cancelled_by IS NOT NULL AND cancelled_at IS NOT NULL)
    OR (status<>'CANCELLED' AND cancellation_reason IS NULL AND cancelled_by IS NULL AND cancelled_at IS NULL)
  );

CREATE FUNCTION public.medhub_guard_encounter_cancellation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status='CANCELLED' THEN
    RAISE EXCEPTION 'Cancelled encounters are immutable';
  END IF;
  IF NEW.status='CANCELLED' THEN
    IF NEW.cancellation_reason IS NULL OR length(btrim(NEW.cancellation_reason))<5
       OR NEW.cancelled_by IS NULL OR NEW.cancelled_at IS NULL THEN
      RAISE EXCEPTION 'Encounter cancellation requires an actor, timestamp and specific reason';
    END IF;
  ELSIF NEW.cancellation_reason IS NOT NULL OR NEW.cancelled_by IS NOT NULL OR NEW.cancelled_at IS NOT NULL THEN
    RAISE EXCEPTION 'Cancellation metadata is only valid for cancelled encounters';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_guard_encounter_cancellation
BEFORE UPDATE ON public.encounters
FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_encounter_cancellation();
