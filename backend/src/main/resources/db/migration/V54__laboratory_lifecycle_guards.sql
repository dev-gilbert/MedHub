-- Phase 3 laboratory lifecycle hardening.
-- Clinical facts and specimen identity are retained; corrections use a new verified result.

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_case()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Laboratory cases are retained for clinical traceability' USING ERRCODE='42501';
  END IF;

  IF ROW(NEW.tenant_id, NEW.facility_id, NEW.order_id, NEW.created_by, NEW.created_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id, OLD.facility_id, OLD.order_id, OLD.created_by, OLD.created_at) THEN
    RAISE EXCEPTION 'Laboratory case identity is immutable' USING ERRCODE='42501';
  END IF;

  IF OLD.status IN ('FINAL','REJECTED') THEN
    RAISE EXCEPTION 'Final or rejected specimen lifecycle is closed' USING ERRCODE='23514';
  END IF;

  IF NOT (
    (OLD.status='REQUESTED' AND NEW.status='COLLECTED') OR
    (OLD.status='COLLECTED' AND NEW.status IN ('RECEIVED','REJECTED')) OR
    (OLD.status='RECEIVED' AND NEW.status IN ('REJECTED','FINAL'))
  ) THEN
    RAISE EXCEPTION 'Invalid laboratory specimen lifecycle transition' USING ERRCODE='23514';
  END IF;

  IF NEW.status IN ('COLLECTED','RECEIVED','FINAL','REJECTED') AND
     (NEW.specimen_reference IS NULL OR length(trim(NEW.specimen_reference))=0 OR NEW.collected_at IS NULL) THEN
    RAISE EXCEPTION 'Collected specimen reference and collection time are required' USING ERRCODE='23514';
  END IF;
  IF NEW.status IN ('RECEIVED','FINAL') AND NEW.received_at IS NULL THEN
    RAISE EXCEPTION 'Specimen receipt time is required' USING ERRCODE='23514';
  END IF;
  IF NEW.status='REJECTED' AND (NEW.rejection_reason IS NULL OR length(trim(NEW.rejection_reason))=0) THEN
    RAISE EXCEPTION 'Specimen rejection reason is required' USING ERRCODE='23514';
  END IF;
  IF NEW.status<>'REJECTED' AND NEW.rejection_reason IS NOT NULL THEN
    RAISE EXCEPTION 'Rejection reason is only valid for rejected specimens' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_lab_case_lifecycle_guard
BEFORE UPDATE OR DELETE ON public.lab_cases
FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_case();

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_draft()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN
    RETURN OLD; -- A draft is removed only when its verified result is committed.
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.case_id,NEW.entered_by)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.case_id,OLD.entered_by) THEN
    RAISE EXCEPTION 'A laboratory draft cannot be reassigned to another author or case' USING ERRCODE='42501';
  END IF;
  IF OLD.amends_id IS DISTINCT FROM NEW.amends_id OR
     OLD.amendment_reason IS DISTINCT FROM NEW.amendment_reason THEN
    RAISE EXCEPTION 'Amendment target and reason are immutable once drafted; create a new amendment draft' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_lab_draft_author_guard
BEFORE UPDATE OR DELETE ON public.lab_drafts
FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_draft();

CREATE OR REPLACE FUNCTION public.medhub_validate_lab_result_chain()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  prior_case uuid;
  prior_tenant uuid;
  prior_facility uuid;
  latest_result uuid;
BEGIN
  IF NEW.amends_id IS NULL THEN
    IF EXISTS (
      SELECT 1 FROM public.lab_results
      WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND case_id=NEW.case_id
    ) THEN
      RAISE EXCEPTION 'A case may have only one original verified result' USING ERRCODE='23505';
    END IF;
    RETURN NEW;
  END IF;

  SELECT tenant_id,facility_id,case_id
    INTO prior_tenant,prior_facility,prior_case
  FROM public.lab_results WHERE id=NEW.amends_id;
  IF NOT FOUND OR prior_tenant<>NEW.tenant_id OR prior_facility<>NEW.facility_id OR prior_case<>NEW.case_id THEN
    RAISE EXCEPTION 'Amendment must reference a result from the same case, tenant and facility' USING ERRCODE='23514';
  END IF;

  SELECT r.id INTO latest_result
  FROM public.lab_results r
  WHERE r.tenant_id=NEW.tenant_id AND r.facility_id=NEW.facility_id AND r.case_id=NEW.case_id
    AND NOT EXISTS (SELECT 1 FROM public.lab_results n WHERE n.amends_id=r.id);
  IF latest_result IS DISTINCT FROM NEW.amends_id THEN
    RAISE EXCEPTION 'Only the latest verified result may be amended' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_lab_result_chain_guard
BEFORE INSERT ON public.lab_results
FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_lab_result_chain();

ALTER TABLE public.lab_cases
  ADD CONSTRAINT lab_case_specimen_reference_nonblank
  CHECK (specimen_reference IS NULL OR length(trim(specimen_reference))>0),
  ADD CONSTRAINT lab_case_rejection_reason_nonblank
  CHECK (rejection_reason IS NULL OR length(trim(rejection_reason))>0);
