-- V41: enforce active identity on duplicate adjudication and merge proposals.
CREATE OR REPLACE FUNCTION public.medhub_require_active_patient_identity()
RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
  patient_uuid UUID;
  related_uuid UUID;
  candidate_uuid UUID;
  match_uuid UUID;
  survivor_uuid UUID;
  source_uuid UUID;
BEGIN
  patient_uuid := NULLIF(to_jsonb(NEW)->>'patient_id','')::uuid;
  IF patient_uuid IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM public.patient_records p
     WHERE p.tenant_id=NEW.tenant_id AND p.id=patient_uuid AND p.record_status='ACTIVE'
  ) THEN
    RAISE EXCEPTION 'New activity cannot be attached to an inactive or merged patient identity'
      USING ERRCODE='23514';
  END IF;

  related_uuid := NULLIF(to_jsonb(NEW)->>'related_patient_id','')::uuid;
  IF related_uuid IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM public.patient_records p
     WHERE p.tenant_id=NEW.tenant_id AND p.id=related_uuid AND p.record_status='ACTIVE'
  ) THEN
    RAISE EXCEPTION 'A relationship cannot target an inactive or merged patient identity'
      USING ERRCODE='23514';
  END IF;

  candidate_uuid := NULLIF(to_jsonb(NEW)->>'candidate_patient_id','')::uuid;
  match_uuid := NULLIF(to_jsonb(NEW)->>'possible_match_patient_id','')::uuid;
  IF candidate_uuid IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM public.patient_records p
     WHERE p.tenant_id=NEW.tenant_id AND p.id=candidate_uuid AND p.record_status='ACTIVE'
  ) THEN
    RAISE EXCEPTION 'Duplicate review candidate must be an active patient identity'
      USING ERRCODE='23514';
  END IF;
  IF match_uuid IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM public.patient_records p
     WHERE p.tenant_id=NEW.tenant_id AND p.id=match_uuid AND p.record_status='ACTIVE'
  ) THEN
    RAISE EXCEPTION 'Duplicate review match must be an active patient identity'
      USING ERRCODE='23514';
  END IF;

  survivor_uuid := NULLIF(to_jsonb(NEW)->>'surviving_patient_id','')::uuid;
  source_uuid := NULLIF(to_jsonb(NEW)->>'merged_patient_id','')::uuid;
  IF survivor_uuid IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM public.patient_records p
     WHERE p.tenant_id=NEW.tenant_id AND p.id=survivor_uuid AND p.record_status='ACTIVE'
  ) THEN
    RAISE EXCEPTION 'Merge survivor must be an active patient identity'
      USING ERRCODE='23514';
  END IF;
  IF source_uuid IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM public.patient_records p
     WHERE p.tenant_id=NEW.tenant_id AND p.id=source_uuid AND p.record_status='ACTIVE'
  ) THEN
    RAISE EXCEPTION 'Merge source must be an active patient identity'
      USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END;
$$;

CREATE TRIGGER trg_duplicate_reviews_active_identity
  BEFORE INSERT OR UPDATE OF candidate_patient_id,possible_match_patient_id
  ON public.patient_duplicate_reviews
  FOR EACH ROW EXECUTE FUNCTION public.medhub_require_active_patient_identity();

CREATE TRIGGER trg_merge_requests_active_identity
  BEFORE INSERT OR UPDATE OF surviving_patient_id,merged_patient_id
  ON public.patient_merge_requests
  FOR EACH ROW EXECUTE FUNCTION public.medhub_require_active_patient_identity();
