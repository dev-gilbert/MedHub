-- V42: serialize patient-linked writes with identity merges.
-- Lock every patient identity referenced by the row in deterministic order.
-- A concurrent insert either commits before the merge and is reparented by it,
-- or waits until after the merge and is rejected because the source is no longer ACTIVE.
CREATE OR REPLACE FUNCTION public.medhub_require_active_patient_identity()
RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
  referenced_patient UUID;
BEGIN
  FOR referenced_patient IN
    SELECT DISTINCT patient_uuid
      FROM unnest(ARRAY[
        NULLIF(to_jsonb(NEW)->>'patient_id','')::uuid,
        NULLIF(to_jsonb(NEW)->>'related_patient_id','')::uuid,
        NULLIF(to_jsonb(NEW)->>'candidate_patient_id','')::uuid,
        NULLIF(to_jsonb(NEW)->>'possible_match_patient_id','')::uuid,
        NULLIF(to_jsonb(NEW)->>'surviving_patient_id','')::uuid,
        NULLIF(to_jsonb(NEW)->>'merged_patient_id','')::uuid
      ]::uuid[]) AS identities(patient_uuid)
     WHERE patient_uuid IS NOT NULL
     ORDER BY patient_uuid
  LOOP
    PERFORM 1
      FROM public.patient_records p
     WHERE p.tenant_id=NEW.tenant_id
       AND p.id=referenced_patient
       AND p.record_status='ACTIVE'
     FOR UPDATE;
    IF NOT FOUND THEN
      RAISE EXCEPTION 'Patient-linked activity and governance require active patient identities'
        USING ERRCODE='23514';
    END IF;
  END LOOP;
  RETURN NEW;
END;
$$;
