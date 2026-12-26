-- Protect clinical prescription provenance and immutable catalog/lot identity.
CREATE OR REPLACE FUNCTION public.medhub_protect_pharmacy_prescription()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP='DELETE' THEN
  RAISE EXCEPTION 'Prescriptions are retained as clinical records' USING ERRCODE='42501';
 END IF;
 IF ROW(NEW.tenant_id,NEW.facility_id,NEW.patient_id,NEW.encounter_id,NEW.medication_id,
        NEW.quantity,NEW.instructions,NEW.prescribed_by,NEW.prescribed_at)
    IS DISTINCT FROM
    ROW(OLD.tenant_id,OLD.facility_id,OLD.patient_id,OLD.encounter_id,OLD.medication_id,
        OLD.quantity,OLD.instructions,OLD.prescribed_by,OLD.prescribed_at) THEN
  RAISE EXCEPTION 'Prescribed clinical content is immutable; create a new prescription' USING ERRCODE='42501';
 END IF;

 IF OLD.status='PENDING' AND NEW.status IN ('APPROVED','REJECTED') THEN
  IF NEW.reviewed_by IS NULL OR NEW.reviewed_at IS NULL OR NEW.reviewed_by=NEW.prescribed_by
     OR NEW.review_note IS NULL OR length(trim(NEW.review_note))=0 THEN
   RAISE EXCEPTION 'Independent review provenance is required' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
 END IF;

 IF OLD.status='APPROVED' AND NEW.status='DISPENSED' THEN
  IF ROW(NEW.reviewed_by,NEW.reviewed_at,NEW.review_note)
     IS DISTINCT FROM ROW(OLD.reviewed_by,OLD.reviewed_at,OLD.review_note)
     OR NOT EXISTS (
       SELECT 1 FROM public.pharmacy_movements m
       WHERE m.tenant_id=OLD.tenant_id AND m.facility_id=OLD.facility_id
         AND m.prescription_id=OLD.id AND m.kind='DISPENSE'
     ) THEN
   RAISE EXCEPTION 'A matching dispense ledger entry is required' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
 END IF;
 RAISE EXCEPTION 'Invalid prescription lifecycle transition' USING ERRCODE='23514';
END $$;
CREATE TRIGGER trg_pharmacy_prescription_lifecycle
 BEFORE UPDATE OR DELETE ON public.pharmacy_prescriptions
 FOR EACH ROW EXECUTE FUNCTION public.medhub_protect_pharmacy_prescription();

CREATE OR REPLACE FUNCTION public.medhub_protect_pharmacy_catalog_identity()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_TABLE_NAME='pharmacy_medications' THEN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Medication catalog entries are retained; deactivate instead' USING ERRCODE='42501'; END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.code,NEW.name,NEW.strength,NEW.unit,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.code,OLD.name,OLD.strength,OLD.unit,OLD.created_by,OLD.created_at) THEN
   RAISE EXCEPTION 'Medication identity is immutable; deactivate and create a replacement' USING ERRCODE='42501';
  END IF;
 ELSE
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Medication lots are retained for traceability' USING ERRCODE='42501'; END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.medication_id,NEW.lot_number,NEW.expiry_date,NEW.created_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.medication_id,OLD.lot_number,OLD.expiry_date,OLD.created_at) THEN
   RAISE EXCEPTION 'Lot identity and expiry are immutable' USING ERRCODE='42501';
  END IF;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_medication_identity
 BEFORE UPDATE OR DELETE ON public.pharmacy_medications
 FOR EACH ROW EXECUTE FUNCTION public.medhub_protect_pharmacy_catalog_identity();
CREATE TRIGGER trg_pharmacy_lot_identity
 BEFORE UPDATE OR DELETE ON public.pharmacy_lots
 FOR EACH ROW EXECUTE FUNCTION public.medhub_protect_pharmacy_catalog_identity();
ALTER TABLE public.pharmacy_prescriptions
 ADD CONSTRAINT pharmacy_review_note_nonblank CHECK(review_note IS NULL OR length(trim(review_note))>0);
