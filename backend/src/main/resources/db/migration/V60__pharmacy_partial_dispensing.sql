-- Phase 3: support safe, traceable partial dispensing.
DROP INDEX IF EXISTS public.pharmacy_one_dispense;

ALTER TABLE public.pharmacy_prescriptions
  ADD COLUMN dispensed_quantity numeric(12,3) NOT NULL DEFAULT 0 CHECK(dispensed_quantity>=0 AND dispensed_quantity<=quantity),
  ADD COLUMN dispensed_at timestamptz,
  ADD COLUMN dispensed_by uuid REFERENCES public.app_users(id);

UPDATE public.pharmacy_prescriptions p
SET dispensed_quantity=coalesce((SELECT sum(m.quantity) FROM public.pharmacy_movements m
  WHERE m.tenant_id=p.tenant_id AND m.facility_id=p.facility_id AND m.prescription_id=p.id AND m.kind='DISPENSE'),0),
    dispensed_at=(SELECT max(m.created_at) FROM public.pharmacy_movements m
      WHERE m.tenant_id=p.tenant_id AND m.facility_id=p.facility_id AND m.prescription_id=p.id AND m.kind='DISPENSE'),
    dispensed_by=(SELECT m.created_by FROM public.pharmacy_movements m
      WHERE m.tenant_id=p.tenant_id AND m.facility_id=p.facility_id AND m.prescription_id=p.id AND m.kind='DISPENSE'
      ORDER BY m.created_at DESC,m.id DESC LIMIT 1)
WHERE p.status='DISPENSED';

ALTER TABLE public.pharmacy_prescriptions DROP CONSTRAINT IF EXISTS pharmacy_prescriptions_status_check;
ALTER TABLE public.pharmacy_prescriptions
  ADD CONSTRAINT pharmacy_prescriptions_status_check
  CHECK(status IN ('PENDING','APPROVED','REJECTED','PARTIALLY_DISPENSED','DISPENSED')),
  ADD CONSTRAINT pharmacy_prescription_dispensing_state_check
  CHECK(
    (status IN ('PENDING','APPROVED','REJECTED') AND dispensed_quantity=0 AND dispensed_at IS NULL AND dispensed_by IS NULL)
    OR (status='PARTIALLY_DISPENSED' AND dispensed_quantity>0 AND dispensed_quantity<quantity AND dispensed_at IS NOT NULL AND dispensed_by IS NOT NULL)
    OR (status='DISPENSED' AND dispensed_quantity=quantity AND dispensed_at IS NOT NULL AND dispensed_by IS NOT NULL)
  );

CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_movement()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  lot_medication uuid;
  lot_expiry date;
  available numeric(12,3);
  prescription_medication uuid;
  prescription_quantity numeric(12,3);
  prescription_dispensed numeric(12,3);
  prescription_status text;
  delta numeric(12,3);
BEGIN
  SELECT medication_id,expiry_date,on_hand_quantity
  INTO lot_medication,lot_expiry,available
  FROM public.pharmacy_lots
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.lot_id
  FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Pharmacy lot not found' USING ERRCODE='23503'; END IF;

  delta:=CASE WHEN NEW.kind IN ('RECEIPT','ADJUST_IN') THEN NEW.quantity ELSE -NEW.quantity END;
  IF delta<0 AND available<NEW.quantity THEN RAISE EXCEPTION 'Insufficient pharmacy stock' USING ERRCODE='23514'; END IF;

  IF NEW.kind='DISPENSE' THEN
    IF lot_expiry<current_date THEN RAISE EXCEPTION 'Expired medication lot cannot be dispensed' USING ERRCODE='23514'; END IF;
    SELECT medication_id,quantity,dispensed_quantity,status
      INTO prescription_medication,prescription_quantity,prescription_dispensed,prescription_status
    FROM public.pharmacy_prescriptions
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.prescription_id
    FOR UPDATE;
    IF NOT FOUND OR prescription_status NOT IN ('APPROVED','PARTIALLY_DISPENSED')
       OR prescription_medication<>lot_medication
       OR prescription_dispensed+NEW.quantity>prescription_quantity THEN
      RAISE EXCEPTION 'Dispense must match an approved prescription and its outstanding quantity' USING ERRCODE='23514';
    END IF;
  END IF;

  UPDATE public.pharmacy_lots SET on_hand_quantity=on_hand_quantity+delta
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.lot_id;
  RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION public.medhub_protect_pharmacy_prescription()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE ledger_dispensed numeric(12,3);
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Prescriptions are retained as clinical records' USING ERRCODE='42501'; END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.patient_id,NEW.encounter_id,NEW.medication_id,
         NEW.quantity,NEW.instructions,NEW.prescribed_by,NEW.prescribed_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.patient_id,OLD.encounter_id,OLD.medication_id,
         OLD.quantity,OLD.instructions,OLD.prescribed_by,OLD.prescribed_at) THEN
    RAISE EXCEPTION 'Prescribed clinical content is immutable; create a new prescription' USING ERRCODE='42501';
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
       IS DISTINCT FROM ROW(OLD.reviewed_by,OLD.reviewed_at,OLD.review_note) THEN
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

CREATE INDEX pharmacy_prescription_dispensing_worklist
  ON public.pharmacy_prescriptions(tenant_id,facility_id,status,prescribed_at)
  WHERE status IN ('APPROVED','PARTIALLY_DISPENSED');
