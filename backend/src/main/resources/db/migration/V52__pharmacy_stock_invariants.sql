-- V52: enforce stock invariants at the database boundary as well as in the service.
-- The lot row is the serialization point for every movement affecting its balance.
CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_movement()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  lot_medication uuid;
  lot_expiry date;
  available numeric(12,3);
  prescription_medication uuid;
  prescription_quantity numeric(12,3);
  prescription_status text;
BEGIN
  SELECT medication_id,expiry_date INTO lot_medication,lot_expiry
    FROM public.pharmacy_lots
   WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.lot_id
   FOR UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Pharmacy lot not found' USING ERRCODE='23503';
  END IF;

  SELECT COALESCE(sum(CASE WHEN kind IN ('RECEIPT','ADJUST_IN') THEN quantity ELSE -quantity END),0)
    INTO available
    FROM public.pharmacy_movements
   WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND lot_id=NEW.lot_id;

  IF NEW.kind IN ('DISPENSE','ADJUST_OUT') AND available < NEW.quantity THEN
    RAISE EXCEPTION 'Insufficient pharmacy stock' USING ERRCODE='23514';
  END IF;

  IF NEW.kind='DISPENSE' THEN
    IF lot_expiry < current_date THEN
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
  RETURN NEW;
END $$;

CREATE TRIGGER trg_pharmacy_movement_validate
 BEFORE INSERT ON public.pharmacy_movements
 FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_pharmacy_movement();

COMMENT ON FUNCTION public.medhub_validate_pharmacy_movement() IS
 'Serializes lot movements and rejects negative stock, expired dispensing and prescription mismatches.';
