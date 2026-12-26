-- A dispense return is only a stock return after the responsible pharmacist attests the item was not administered.
ALTER TABLE public.pharmacy_dispense_returns
  ADD COLUMN unadministered_confirmed boolean,
  ADD CONSTRAINT pharmacy_dispense_return_unadministered_check
    CHECK(unadministered_confirmed IS NULL OR unadministered_confirmed=true);

CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_dispense_return()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  original_kind text;
  original_lot uuid;
  original_quantity numeric(12,3);
  return_kind text;
  return_lot uuid;
  return_quantity numeric(12,3);
  returned_before numeric(12,3);
BEGIN
  SELECT kind,lot_id,quantity INTO original_kind,original_lot,original_quantity
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.original_movement_id
  FOR UPDATE;
  SELECT kind,lot_id,quantity INTO return_kind,return_lot,return_quantity
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.return_movement_id;
  SELECT coalesce(sum(quantity),0) INTO returned_before
  FROM public.pharmacy_dispense_returns
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND original_movement_id=NEW.original_movement_id;
  IF NEW.unadministered_confirmed IS DISTINCT FROM true
     OR original_kind<>'DISPENSE' OR return_kind<>'ADJUST_IN'
     OR original_lot<>return_lot OR return_quantity<>NEW.quantity
     OR returned_before+NEW.quantity>original_quantity THEN
    RAISE EXCEPTION 'Return requires pharmacist attestation and must match an unreturned quantity from the original dispense movement' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
