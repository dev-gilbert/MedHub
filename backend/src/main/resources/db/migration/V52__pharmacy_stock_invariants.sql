-- V52: serialize every movement on its lot row and maintain a protected on-hand counter.
ALTER TABLE pharmacy_lots ADD COLUMN on_hand_quantity numeric(12,3) NOT NULL DEFAULT 0
 CHECK(on_hand_quantity>=0);
UPDATE pharmacy_lots l SET on_hand_quantity=coalesce((
 SELECT sum(CASE WHEN m.kind IN ('RECEIPT','ADJUST_IN') THEN m.quantity ELSE -m.quantity END)
 FROM pharmacy_movements m WHERE m.tenant_id=l.tenant_id AND m.facility_id=l.facility_id AND m.lot_id=l.id
),0);

CREATE OR REPLACE FUNCTION public.medhub_protect_pharmacy_lot_balance()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.on_hand_quantity IS DISTINCT FROM OLD.on_hand_quantity AND pg_trigger_depth()=1 THEN
  RAISE EXCEPTION 'On-hand quantity is maintained by the immutable stock ledger' USING ERRCODE='42501';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_lot_balance_protected
 BEFORE UPDATE OF on_hand_quantity ON public.pharmacy_lots
 FOR EACH ROW EXECUTE FUNCTION public.medhub_protect_pharmacy_lot_balance();

CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_movement()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  lot_medication uuid;
  lot_expiry date;
  available numeric(12,3);
  prescription_medication uuid;
  prescription_quantity numeric(12,3);
  prescription_status text;
  delta numeric(12,3);
BEGIN
 SELECT medication_id,expiry_date,on_hand_quantity
 INTO lot_medication,lot_expiry,available
 FROM public.pharmacy_lots
 WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.lot_id
 FOR UPDATE;
 IF NOT FOUND THEN
  RAISE EXCEPTION 'Pharmacy lot not found' USING ERRCODE='23503';
 END IF;

 delta:=CASE WHEN NEW.kind IN ('RECEIPT','ADJUST_IN') THEN NEW.quantity ELSE -NEW.quantity END;
 IF delta<0 AND available<NEW.quantity THEN
  RAISE EXCEPTION 'Insufficient pharmacy stock' USING ERRCODE='23514';
 END IF;

 IF NEW.kind='DISPENSE' THEN
  IF lot_expiry<current_date THEN
   RAISE EXCEPTION 'Expired medication lot cannot be dispensed' USING ERRCODE='23514';
  END IF;
  SELECT medication_id,quantity,status INTO prescription_medication,prescription_quantity,prescription_status
  FROM public.pharmacy_prescriptions
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.prescription_id
  FOR UPDATE;
  IF NOT FOUND OR prescription_status<>'APPROVED'
    OR prescription_medication<>lot_medication OR prescription_quantity<>NEW.quantity THEN
   RAISE EXCEPTION 'Dispense must match an approved prescription and its full quantity' USING ERRCODE='23514';
  END IF;
 END IF;

 UPDATE public.pharmacy_lots SET on_hand_quantity=on_hand_quantity+delta
 WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.lot_id;
 RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_movement_validate
 BEFORE INSERT ON public.pharmacy_movements
 FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_pharmacy_movement();
COMMENT ON FUNCTION public.medhub_validate_pharmacy_movement() IS
 'Serializes movements on the lot row, protects on-hand quantity and rejects negative stock, expired dispensing and prescription mismatches.';
