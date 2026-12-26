-- V40: prevent new operational activity from being attached to a merged identity.
-- Historical rows remain queryable; the merge workflow reassigns supported active
-- links and leaves consent/proxy/merge provenance source references intact.
CREATE OR REPLACE FUNCTION public.medhub_require_active_patient_identity()
RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
  patient_uuid UUID;
  related_uuid UUID;
BEGIN
  patient_uuid := NULLIF(to_jsonb(NEW)->>'patient_id','')::uuid;
  IF patient_uuid IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM public.patient_records p
     WHERE p.tenant_id=NEW.tenant_id AND p.id=patient_uuid AND p.record_status='ACTIVE'
  ) THEN
    RAISE EXCEPTION 'New activity cannot be attached to an inactive or merged patient identity'
      USING ERRCODE='23514';
  END IF;

  IF to_jsonb(NEW) ? 'related_patient_id' THEN
    related_uuid := NULLIF(to_jsonb(NEW)->>'related_patient_id','')::uuid;
    IF related_uuid IS NOT NULL AND NOT EXISTS (
      SELECT 1 FROM public.patient_records p
       WHERE p.tenant_id=NEW.tenant_id AND p.id=related_uuid AND p.record_status='ACTIVE'
    ) THEN
      RAISE EXCEPTION 'A relationship cannot target an inactive or merged patient identity'
        USING ERRCODE='23514';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

DO $$
DECLARE table_name TEXT;
BEGIN
  FOREACH table_name IN ARRAY ARRAY[
    'patient_identifiers','patient_relationships','patient_consents',
    'patient_representative_authorities','patient_consent_events',
    'appointments','queue_tickets','triage_observations','encounters',
    'clinical_orders','invoices','follow_up_tasks'
  ] LOOP
    EXECUTE format(
      'CREATE TRIGGER %I BEFORE INSERT OR UPDATE ON public.%I
       FOR EACH ROW EXECUTE FUNCTION public.medhub_require_active_patient_identity()',
      'trg_'||table_name||'_active_patient_identity',table_name);
  END LOOP;
END $$;
