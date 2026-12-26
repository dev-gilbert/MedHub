-- Phase 3 pharmacy: explicit prescriber-authored directions and signature provenance.
-- Legacy prescriptions remain readable; every new prescription must provide all directions.
ALTER TABLE public.pharmacy_prescriptions
  ADD COLUMN dose_instruction VARCHAR(160),
  ADD COLUMN route_code VARCHAR(40),
  ADD COLUMN frequency_instruction VARCHAR(120),
  ADD COLUMN duration_instruction VARCHAR(120),
  ADD COLUMN signed_by UUID REFERENCES public.app_users(id),
  ADD COLUMN signed_at TIMESTAMPTZ;

ALTER TABLE public.pharmacy_prescriptions
  ADD CONSTRAINT ck_pharmacy_prescription_dose_nonblank
    CHECK(dose_instruction IS NULL OR length(trim(dose_instruction)) BETWEEN 1 AND 160),
  ADD CONSTRAINT ck_pharmacy_prescription_route_nonblank
    CHECK(route_code IS NULL OR length(trim(route_code)) BETWEEN 1 AND 40),
  ADD CONSTRAINT ck_pharmacy_prescription_frequency_nonblank
    CHECK(frequency_instruction IS NULL OR length(trim(frequency_instruction)) BETWEEN 1 AND 120),
  ADD CONSTRAINT ck_pharmacy_prescription_duration_nonblank
    CHECK(duration_instruction IS NULL OR length(trim(duration_instruction)) BETWEEN 1 AND 120),
  ADD CONSTRAINT ck_pharmacy_prescription_signature_pair
    CHECK((signed_by IS NULL AND signed_at IS NULL) OR
          (signed_by=prescribed_by AND signed_at IS NOT NULL));

CREATE OR REPLACE FUNCTION public.medhub_require_complete_prescription()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.dose_instruction IS NULL OR length(trim(NEW.dose_instruction))=0
     OR NEW.route_code IS NULL OR length(trim(NEW.route_code))=0
     OR NEW.frequency_instruction IS NULL OR length(trim(NEW.frequency_instruction))=0
     OR NEW.duration_instruction IS NULL OR length(trim(NEW.duration_instruction))=0
     OR NEW.signed_by IS NULL OR NEW.signed_by IS DISTINCT FROM NEW.prescribed_by
     OR NEW.signed_at IS NULL THEN
    RAISE EXCEPTION 'New prescriptions require explicit dose, route, frequency, duration and prescriber signature'
      USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_pharmacy_prescription_complete
BEFORE INSERT ON public.pharmacy_prescriptions
FOR EACH ROW EXECUTE FUNCTION public.medhub_require_complete_prescription();

-- Extend the existing lifecycle guard without weakening partial dispensing,
-- cancellation, independent review or append-only ledger invariants.
CREATE OR REPLACE FUNCTION public.medhub_protect_pharmacy_prescription()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE ledger_dispensed numeric(12,3);
BEGIN
  IF TG_OP='DELETE' THEN
    RAISE EXCEPTION 'Prescriptions are retained as clinical records' USING ERRCODE='42501';
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.patient_id,NEW.encounter_id,NEW.medication_id,
         NEW.quantity,NEW.instructions,NEW.dose_instruction,NEW.route_code,
         NEW.frequency_instruction,NEW.duration_instruction,NEW.prescribed_by,
         NEW.prescribed_at,NEW.signed_by,NEW.signed_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.patient_id,OLD.encounter_id,OLD.medication_id,
         OLD.quantity,OLD.instructions,OLD.dose_instruction,OLD.route_code,
         OLD.frequency_instruction,OLD.duration_instruction,OLD.prescribed_by,
         OLD.prescribed_at,OLD.signed_by,OLD.signed_at) THEN
    RAISE EXCEPTION 'Prescribed clinical content and signature are immutable; create a new prescription'
      USING ERRCODE='42501';
  END IF;

  IF OLD.status IN ('PENDING','APPROVED') AND NEW.status='CANCELLED' THEN
    IF NEW.cancelled_by IS NULL OR NEW.cancelled_at IS NULL OR NEW.cancellation_reason IS NULL
       OR length(trim(NEW.cancellation_reason))=0
       OR ROW(NEW.reviewed_by,NEW.reviewed_at,NEW.review_note)
          IS DISTINCT FROM ROW(OLD.reviewed_by,OLD.reviewed_at,OLD.review_note)
       OR NEW.dispensed_quantity<>0 OR EXISTS(
         SELECT 1 FROM public.pharmacy_movements m
         WHERE m.tenant_id=OLD.tenant_id AND m.facility_id=OLD.facility_id
           AND m.prescription_id=OLD.id AND m.kind='DISPENSE'
       ) THEN
      RAISE EXCEPTION 'Only unfilled prescriptions may be cancelled with actor and reason' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;

  IF OLD.status='PENDING' AND NEW.status IN ('APPROVED','REJECTED') THEN
    IF NEW.reviewed_by IS NULL OR NEW.reviewed_at IS NULL OR NEW.reviewed_by=NEW.prescribed_by
       OR NEW.review_note IS NULL OR length(trim(NEW.review_note))=0
       OR NEW.dispensed_quantity<>0 OR NEW.dispensed_at IS NOT NULL OR NEW.dispensed_by IS NOT NULL THEN
      RAISE EXCEPTION 'Independent review provenance is required' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;

  IF OLD.status IN ('APPROVED','PARTIALLY_DISPENSED')
     AND NEW.status IN ('PARTIALLY_DISPENSED','DISPENSED') THEN
    IF ROW(NEW.reviewed_by,NEW.reviewed_at,NEW.review_note)
       IS DISTINCT FROM ROW(OLD.reviewed_by,OLD.reviewed_at,OLD.review_note)
       OR NEW.cancelled_by IS NOT NULL OR NEW.cancelled_at IS NOT NULL OR NEW.cancellation_reason IS NOT NULL THEN
      RAISE EXCEPTION 'Prescription review provenance is immutable' USING ERRCODE='23514';
    END IF;
    SELECT coalesce(sum(m.quantity),0) INTO ledger_dispensed
    FROM public.pharmacy_movements m
    WHERE m.tenant_id=OLD.tenant_id AND m.facility_id=OLD.facility_id
      AND m.prescription_id=OLD.id AND m.kind='DISPENSE';
    IF NEW.dispensed_quantity<>ledger_dispensed OR NEW.dispensed_by IS NULL OR NEW.dispensed_at IS NULL THEN
      RAISE EXCEPTION 'Dispensed quantity must match the immutable dispense ledger' USING ERRCODE='23514';
    END IF;
    IF NEW.status='PARTIALLY_DISPENSED' AND NOT (NEW.dispensed_quantity>0 AND NEW.dispensed_quantity<NEW.quantity) THEN
      RAISE EXCEPTION 'Partial dispensing must leave an outstanding quantity' USING ERRCODE='23514';
    END IF;
    IF NEW.status='DISPENSED' AND NEW.dispensed_quantity<>NEW.quantity THEN
      RAISE EXCEPTION 'Prescription cannot close before the full quantity is dispensed' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'Invalid prescription lifecycle transition' USING ERRCODE='23514';
END $$;
