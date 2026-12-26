-- Tighten receiving invariants: the PO counters must equal posted receipt evidence.
CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_purchase_order_line()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  order_status text;
  documented_received numeric(12,3);
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Purchase order lines are retained for procurement audit' USING ERRCODE='42501'; END IF;
  IF TG_OP='INSERT' THEN
    SELECT status INTO order_status FROM public.pharmacy_purchase_orders
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.purchase_order_id FOR UPDATE;
    IF order_status<>'DRAFT' THEN RAISE EXCEPTION 'Lines can only be added to draft purchase orders' USING ERRCODE='23514'; END IF;
    IF NEW.received_quantity<>0 THEN RAISE EXCEPTION 'New purchase order lines cannot start as received' USING ERRCODE='23514'; END IF;
    RETURN NEW;
  END IF;

  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.purchase_order_id,NEW.medication_id,NEW.ordered_quantity,NEW.unit_cost)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.purchase_order_id,OLD.medication_id,OLD.ordered_quantity,OLD.unit_cost) THEN
    RAISE EXCEPTION 'Approved purchase order line content is immutable' USING ERRCODE='42501';
  END IF;
  SELECT status INTO order_status FROM public.pharmacy_purchase_orders
  WHERE tenant_id=OLD.tenant_id AND facility_id=OLD.facility_id AND id=OLD.purchase_order_id;
  SELECT coalesce(sum(quantity),0) INTO documented_received
  FROM public.pharmacy_goods_receipt_lines
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND purchase_order_line_id=NEW.id;
  IF order_status NOT IN ('APPROVED','PARTIALLY_RECEIVED') OR
     NEW.received_quantity<OLD.received_quantity OR NEW.received_quantity>NEW.ordered_quantity
     OR NEW.received_quantity<>documented_received THEN
    RAISE EXCEPTION 'Received quantity must equal posted goods receipt evidence' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_purchase_order()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE total_lines integer; fully_received integer; received_lines integer;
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
  IF OLD.status IN ('APPROVED','PARTIALLY_RECEIVED') AND NEW.status IN ('PARTIALLY_RECEIVED','RECEIVED') THEN
    SELECT count(*),count(*) FILTER(WHERE received_quantity=ordered_quantity),
      count(*) FILTER(WHERE received_quantity>0)
    INTO total_lines,fully_received,received_lines
    FROM public.pharmacy_purchase_order_lines
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND purchase_order_id=NEW.id;
    IF NEW.status='RECEIVED' AND (total_lines=0 OR fully_received<>total_lines) THEN
      RAISE EXCEPTION 'Purchase order cannot close before every line is fully received' USING ERRCODE='23514';
    END IF;
    IF NEW.status='PARTIALLY_RECEIVED' AND (received_lines=0 OR fully_received=total_lines) THEN
      RAISE EXCEPTION 'Partial receipt status requires both received and outstanding quantities' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'Invalid purchase order lifecycle transition' USING ERRCODE='23514';
END $$;

CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_receipt_line()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  receipt_order uuid;
  line_order uuid;
  line_medication uuid;
  ordered numeric(12,3);
  already_received numeric(12,3);
  lot_medication uuid;
  movement_kind text;
  movement_quantity numeric(12,3);
  movement_lot uuid;
BEGIN
  SELECT purchase_order_id INTO receipt_order FROM public.pharmacy_goods_receipts
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.receipt_id;
  SELECT purchase_order_id,medication_id,ordered_quantity,received_quantity
    INTO line_order,line_medication,ordered,already_received
  FROM public.pharmacy_purchase_order_lines
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.purchase_order_line_id
  FOR UPDATE;
  SELECT medication_id INTO lot_medication FROM public.pharmacy_lots
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.lot_id;
  SELECT kind,quantity,lot_id INTO movement_kind,movement_quantity,movement_lot
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.movement_id;
  IF receipt_order IS NULL OR line_order<>receipt_order OR line_medication<>lot_medication
     OR movement_kind<>'RECEIPT' OR movement_quantity<>NEW.quantity OR movement_lot<>NEW.lot_id
     OR already_received+NEW.quantity>ordered THEN
    RAISE EXCEPTION 'Goods receipt line must match its purchase order, medication, lot, quantity and stock ledger entry' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_goods_receipt()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE order_status text;
BEGIN
  IF TG_OP<>'INSERT' THEN RAISE EXCEPTION 'Goods receipt records are append-only' USING ERRCODE='42501'; END IF;
  SELECT status INTO order_status FROM public.pharmacy_purchase_orders
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.purchase_order_id FOR UPDATE;
  IF order_status NOT IN ('APPROVED','PARTIALLY_RECEIVED') THEN
    RAISE EXCEPTION 'Goods receipts require an approved purchase order with outstanding quantities' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_goods_receipt_state
BEFORE INSERT OR UPDATE OR DELETE ON public.pharmacy_goods_receipts
FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_goods_receipt();
