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
  IF delta<0 AND (NEW.unit_cost IS DISTINCT FROM lot_unit_cost OR NEW.cost_currency<>lot_cost_currency) THEN
    RAISE EXCEPTION 'Stock outflow must use the current immutable lot cost basis' USING ERRCODE='23514';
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


-- Supplier receipt cost must equal the immutable purchase-order line price.
CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_receipt_cost()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE expected_cost numeric(14,2); actual_cost numeric(14,2); actual_currency char(3);
BEGIN
  SELECT pol.unit_cost,m.unit_cost,m.cost_currency
    INTO expected_cost,actual_cost,actual_currency
  FROM public.pharmacy_purchase_order_lines pol
  JOIN public.pharmacy_movements m ON m.tenant_id=NEW.tenant_id
    AND m.facility_id=NEW.facility_id AND m.id=NEW.movement_id
  WHERE pol.tenant_id=NEW.tenant_id AND pol.facility_id=NEW.facility_id
    AND pol.id=NEW.purchase_order_line_id;
  IF expected_cost IS NULL OR actual_cost IS DISTINCT FROM expected_cost OR actual_currency<>'RWF' THEN
    RAISE EXCEPTION 'Receipt movement cost must match the approved purchase-order line in RWF' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_receipt_cost
  AFTER INSERT ON public.pharmacy_goods_receipt_lines
  FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_pharmacy_receipt_cost();

-- A transfer carries the source lot's cost basis into the destination movement.
CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_transfer_cost()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE source_cost numeric(14,2); source_currency char(3);
        out_cost numeric(14,2); out_currency char(3);
        in_cost numeric(14,2); in_currency char(3);
BEGIN
  SELECT unit_cost,cost_currency INTO source_cost,source_currency
  FROM public.pharmacy_lots
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.source_facility_id AND id=NEW.source_lot_id;
  SELECT unit_cost,cost_currency INTO out_cost,out_currency
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.source_facility_id AND id=NEW.source_movement_id;
  SELECT unit_cost,cost_currency INTO in_cost,in_currency
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.destination_facility_id AND id=NEW.destination_movement_id;
  IF out_cost IS DISTINCT FROM source_cost OR in_cost IS DISTINCT FROM source_cost
     OR out_currency<>source_currency OR in_currency<>source_currency THEN
    RAISE EXCEPTION 'Transfer movements must preserve the source lot cost basis' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_transfer_cost
  BEFORE INSERT ON public.pharmacy_stock_transfers
  FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_pharmacy_transfer_cost();


-- A returned dispense must reverse the exact original issue cost.
CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_return_cost()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE expected_cost numeric(14,2); actual_cost numeric(14,2); expected_currency char(3); actual_currency char(3);
BEGIN
  SELECT unit_cost,cost_currency INTO expected_cost,expected_currency
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.original_movement_id;
  SELECT unit_cost,cost_currency INTO actual_cost,actual_currency
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.return_movement_id;
  IF expected_cost IS DISTINCT FROM actual_cost OR expected_currency<>actual_currency THEN
    RAISE EXCEPTION 'Dispense return must preserve the original issue cost basis' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_return_cost
  AFTER INSERT ON public.pharmacy_dispense_returns
  FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_pharmacy_return_cost();

-- Stocktake adjustments preserve the lot's current moving-average cost.
CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_stocktake_cost()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE movement_cost numeric(14,2); lot_cost numeric(14,2); movement_currency char(3); lot_currency char(3);
BEGIN
  IF NEW.movement_id IS NULL THEN RETURN NEW; END IF;
  SELECT unit_cost,cost_currency INTO movement_cost,movement_currency
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.movement_id;
  SELECT unit_cost,cost_currency INTO lot_cost,lot_currency
  FROM public.pharmacy_lots
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.lot_id;
  IF movement_cost IS DISTINCT FROM lot_cost OR movement_currency<>lot_currency THEN
    RAISE EXCEPTION 'Stocktake adjustment must preserve the lot cost basis' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_stocktake_cost
  AFTER INSERT ON public.pharmacy_stocktake_lines
  FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_pharmacy_stocktake_cost();
