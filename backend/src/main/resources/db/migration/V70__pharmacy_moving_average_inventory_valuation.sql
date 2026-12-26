-- Phase 3 inventory valuation: immutable movement cost snapshots and moving weighted-average lot cost.
-- Legacy and manually received stock without acquisition evidence remains explicitly unvalued.
ALTER TABLE public.pharmacy_lots
  ADD COLUMN unit_cost NUMERIC(14,2),
  ADD COLUMN cost_currency CHAR(3) NOT NULL DEFAULT 'RWF',
  ADD CONSTRAINT ck_pharmacy_lot_unit_cost_nonnegative CHECK(unit_cost IS NULL OR unit_cost>=0),
  ADD CONSTRAINT ck_pharmacy_lot_cost_currency CHECK(cost_currency ~ '^[A-Z]{3}$');

ALTER TABLE public.pharmacy_movements
  ADD COLUMN unit_cost NUMERIC(14,2),
  ADD COLUMN cost_currency CHAR(3) NOT NULL DEFAULT 'RWF',
  ADD CONSTRAINT ck_pharmacy_movement_unit_cost_nonnegative CHECK(unit_cost IS NULL OR unit_cost>=0),
  ADD CONSTRAINT ck_pharmacy_movement_cost_currency CHECK(cost_currency ~ '^[A-Z]{3}$');

CREATE OR REPLACE FUNCTION public.medhub_protect_pharmacy_lot_cost()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF ROW(NEW.unit_cost,NEW.cost_currency) IS DISTINCT FROM ROW(OLD.unit_cost,OLD.cost_currency)
     AND pg_trigger_depth()=1 THEN
    RAISE EXCEPTION 'Lot valuation is maintained by immutable stock movement evidence' USING ERRCODE='42501';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_lot_cost_protected
  BEFORE UPDATE OF unit_cost,cost_currency ON public.pharmacy_lots
  FOR EACH ROW EXECUTE FUNCTION public.medhub_protect_pharmacy_lot_cost();

CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_movement()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  lot_medication uuid;
  lot_expiry date;
  available numeric(12,3);
  lot_unit_cost numeric(14,2);
  lot_cost_currency char(3);
  next_unit_cost numeric(14,2);
  next_cost_currency char(3);
  prescription_medication uuid;
  prescription_quantity numeric(12,3);
  prescription_dispensed_quantity numeric(12,3);
  prescription_status text;
  delta numeric(12,3);
BEGIN
  SELECT medication_id,expiry_date,on_hand_quantity,unit_cost,cost_currency
    INTO lot_medication,lot_expiry,available,lot_unit_cost,lot_cost_currency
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
    SELECT medication_id,quantity,status,dispensed_quantity INTO prescription_medication,prescription_quantity,prescription_status,prescription_dispensed_quantity
    FROM public.pharmacy_prescriptions
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.prescription_id
    FOR UPDATE;
    IF NOT FOUND OR prescription_status NOT IN ('APPROVED','PARTIALLY_DISPENSED')
       OR prescription_medication<>lot_medication OR prescription_quantity-prescription_dispensed_quantity<NEW.quantity THEN
      RAISE EXCEPTION 'Dispense must match an approved prescription and outstanding quantity' USING ERRCODE='23514';
    END IF;
  END IF;

  next_cost_currency:=lot_cost_currency;
  IF delta>0 THEN
    IF available=0 THEN
      next_unit_cost:=NEW.unit_cost;
      next_cost_currency:=NEW.cost_currency;
    ELSIF lot_unit_cost IS NULL OR NEW.unit_cost IS NULL
       OR lot_cost_currency<>NEW.cost_currency THEN
      next_unit_cost:=NULL;
    ELSE
      next_unit_cost:=round(((available*lot_unit_cost)+(NEW.quantity*NEW.unit_cost))/(available+NEW.quantity),2);
    END IF;
  ELSE
    next_unit_cost:=lot_unit_cost;
  END IF;

  UPDATE public.pharmacy_lots
    SET on_hand_quantity=on_hand_quantity+delta,
        unit_cost=next_unit_cost,
        cost_currency=next_cost_currency
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.lot_id;
  RETURN NEW;
END $$;

COMMENT ON FUNCTION public.medhub_validate_pharmacy_movement() IS
 'Serializes movements on the lot row, protects on-hand quantity and maintains a moving weighted-average cost from immutable movement snapshots.';
