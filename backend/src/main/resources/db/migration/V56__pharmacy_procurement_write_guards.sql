-- Phase 3: database-enforced procurement and inventory provenance.
ALTER TABLE public.pharmacy_stock_transfers
  ADD COLUMN source_movement_id uuid,
  ADD COLUMN destination_movement_id uuid;

ALTER TABLE public.pharmacy_stock_transfers
  ADD CONSTRAINT fk_pharmacy_transfer_source_movement
    FOREIGN KEY(tenant_id,source_facility_id,source_movement_id)
    REFERENCES public.pharmacy_movements(tenant_id,facility_id,id),
  ADD CONSTRAINT fk_pharmacy_transfer_destination_movement
    FOREIGN KEY(tenant_id,destination_facility_id,destination_movement_id)
    REFERENCES public.pharmacy_movements(tenant_id,facility_id,id),
  ADD CONSTRAINT ck_pharmacy_transfer_movement_pair
    CHECK(source_movement_id IS NOT NULL AND destination_movement_id IS NOT NULL);

CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_supplier()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Supplier records are retained; deactivate instead' USING ERRCODE='42501'; END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.supplier_code,NEW.name,NEW.phone,NEW.email,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.supplier_code,OLD.name,OLD.phone,OLD.email,OLD.created_by,OLD.created_at) THEN
    RAISE EXCEPTION 'Supplier identity is immutable' USING ERRCODE='42501';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_supplier_guard
BEFORE UPDATE OR DELETE ON public.pharmacy_suppliers
FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_supplier();

CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_purchase_order()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Purchase orders are retained for procurement audit' USING ERRCODE='42501'; END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.supplier_id,NEW.order_number,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.supplier_id,OLD.order_number,OLD.created_by,OLD.created_at) THEN
    RAISE EXCEPTION 'Purchase order identity is immutable' USING ERRCODE='42501';
  END IF;
  IF OLD.status='DRAFT' AND NEW.status='APPROVED' THEN
    IF NEW.approved_by IS NULL OR NEW.approved_at IS NULL THEN
      RAISE EXCEPTION 'Purchase order approval provenance is required' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  IF OLD.status='DRAFT' AND NEW.status='CANCELLED' THEN RETURN NEW; END IF;
  IF OLD.status='APPROVED' AND NEW.status IN ('PARTIALLY_RECEIVED','RECEIVED') THEN RETURN NEW; END IF;
  IF OLD.status='PARTIALLY_RECEIVED' AND NEW.status IN ('PARTIALLY_RECEIVED','RECEIVED') THEN RETURN NEW; END IF;
  RAISE EXCEPTION 'Invalid purchase order lifecycle transition' USING ERRCODE='23514';
END $$;
CREATE TRIGGER trg_pharmacy_purchase_order_guard
BEFORE UPDATE OR DELETE ON public.pharmacy_purchase_orders
FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_purchase_order();

CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_purchase_order_line()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE order_status text;
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Purchase order lines are retained for procurement audit' USING ERRCODE='42501'; END IF;
  IF TG_OP='INSERT' THEN
    SELECT status INTO order_status FROM public.pharmacy_purchase_orders
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.purchase_order_id FOR UPDATE;
    IF order_status<>'DRAFT' THEN RAISE EXCEPTION 'Lines can only be added to draft purchase orders' USING ERRCODE='23514'; END IF;
    RETURN NEW;
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.purchase_order_id,NEW.medication_id,NEW.ordered_quantity,NEW.unit_cost)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.purchase_order_id,OLD.medication_id,OLD.ordered_quantity,OLD.unit_cost) THEN
    RAISE EXCEPTION 'Approved purchase order line content is immutable' USING ERRCODE='42501';
  END IF;
  SELECT status INTO order_status FROM public.pharmacy_purchase_orders
  WHERE tenant_id=OLD.tenant_id AND facility_id=OLD.facility_id AND id=OLD.purchase_order_id;
  IF order_status NOT IN ('APPROVED','PARTIALLY_RECEIVED') OR
     NEW.received_quantity<OLD.received_quantity OR NEW.received_quantity>NEW.ordered_quantity THEN
    RAISE EXCEPTION 'Only receipt posting may increase received quantity on an approved line' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_purchase_order_line_guard
BEFORE INSERT OR UPDATE OR DELETE ON public.pharmacy_purchase_order_lines
FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_purchase_order_line();

CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_supply_append_only()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'Procurement and inventory evidence is append-only' USING ERRCODE='42501';
END $$;

DO $$ DECLARE t text; BEGIN
  FOREACH t IN ARRAY ARRAY[
    'pharmacy_goods_receipts','pharmacy_goods_receipt_lines',
    'pharmacy_stock_transfers','pharmacy_stocktakes','pharmacy_stocktake_lines',
    'pharmacy_reconciliation_runs','pharmacy_reconciliation_lines'
  ] LOOP
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON public.%I FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_supply_append_only()', 'trg_'||t||'_append_only', t);
  END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_receipt_line()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  receipt_order uuid;
  line_order uuid;
  line_medication uuid;
  lot_medication uuid;
  movement_kind text;
  movement_quantity numeric(12,3);
  movement_lot uuid;
BEGIN
  SELECT purchase_order_id INTO receipt_order FROM public.pharmacy_goods_receipts
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.receipt_id;
  SELECT purchase_order_id,medication_id INTO line_order,line_medication
  FROM public.pharmacy_purchase_order_lines
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.purchase_order_line_id;
  SELECT medication_id INTO lot_medication FROM public.pharmacy_lots
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.lot_id;
  SELECT kind,quantity,lot_id INTO movement_kind,movement_quantity,movement_lot
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.movement_id;
  IF receipt_order IS NULL OR line_order<>receipt_order OR line_medication<>lot_medication
     OR movement_kind<>'RECEIPT' OR movement_quantity<>NEW.quantity OR movement_lot<>NEW.lot_id THEN
    RAISE EXCEPTION 'Goods receipt line must match its purchase order, medication, lot and stock ledger entry' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_receipt_line_provenance
BEFORE INSERT ON public.pharmacy_goods_receipt_lines
FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_pharmacy_receipt_line();

CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_stocktake_line()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  movement_kind text;
  movement_quantity numeric(12,3);
  movement_lot uuid;
  expected_kind text;
BEGIN
  IF NEW.counted_quantity=NEW.expected_quantity THEN
    IF NEW.movement_id IS NOT NULL THEN RAISE EXCEPTION 'No movement is allowed when the stocktake count matches system quantity' USING ERRCODE='23514'; END IF;
    RETURN NEW;
  END IF;
  SELECT kind,quantity,lot_id INTO movement_kind,movement_quantity,movement_lot
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.movement_id;
  expected_kind:=CASE WHEN NEW.counted_quantity>NEW.expected_quantity THEN 'ADJUST_IN' ELSE 'ADJUST_OUT' END;
  IF movement_kind<>expected_kind OR movement_quantity<>abs(NEW.counted_quantity-NEW.expected_quantity) OR movement_lot<>NEW.lot_id THEN
    RAISE EXCEPTION 'Stocktake variance must match its immutable adjustment movement' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_stocktake_line_provenance
BEFORE INSERT ON public.pharmacy_stocktake_lines
FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_pharmacy_stocktake_line();

CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_transfer_provenance()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE source_kind text; destination_kind text; source_qty numeric(12,3); destination_qty numeric(12,3);
  source_lot uuid; destination_lot uuid;
BEGIN
  SELECT kind,quantity,lot_id INTO source_kind,source_qty,source_lot
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.source_facility_id AND id=NEW.source_movement_id;
  SELECT kind,quantity,lot_id INTO destination_kind,destination_qty,destination_lot
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.destination_facility_id AND id=NEW.destination_movement_id;
  IF source_kind<>'ADJUST_OUT' OR destination_kind<>'RECEIPT'
     OR source_qty<>NEW.quantity OR destination_qty<>NEW.quantity
     OR source_lot<>NEW.source_lot_id OR destination_lot<>NEW.destination_lot_id THEN
    RAISE EXCEPTION 'Transfer requires matching source and destination ledger movements' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_transfer_provenance
BEFORE INSERT ON public.pharmacy_stock_transfers
FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_pharmacy_transfer_provenance();
