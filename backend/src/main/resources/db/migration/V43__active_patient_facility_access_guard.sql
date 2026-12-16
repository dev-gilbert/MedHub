-- V43: do not allow facility access to be created or reactivated for merged identities.
CREATE OR REPLACE FUNCTION public.medhub_require_active_patient_facility_access()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
  IF NEW.access_status='ACTIVE' THEN
    PERFORM 1
      FROM public.patient_records p
     WHERE p.tenant_id=NEW.tenant_id
       AND p.id=NEW.patient_id
       AND p.record_status='ACTIVE'
     FOR UPDATE;
    IF NOT FOUND THEN
      RAISE EXCEPTION 'Facility access requires an active patient identity'
        USING ERRCODE='23514';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

CREATE TRIGGER trg_patient_facility_access_active_identity
  BEFORE INSERT OR UPDATE OF patient_id,access_status
  ON public.patient_facility_access
  FOR EACH ROW EXECUTE FUNCTION public.medhub_require_active_patient_facility_access();
