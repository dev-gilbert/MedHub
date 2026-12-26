-- Phase 3 procurement and inventory-control records.
CREATE TABLE pharmacy_suppliers (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 supplier_code text NOT NULL, name text NOT NULL, phone text, email text,
 active boolean NOT NULL DEFAULT true, created_by uuid NOT NULL REFERENCES app_users(id),
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,facility_id,id), UNIQUE(tenant_id,facility_id,supplier_code),
 FOREIGN KEY(tenant_id,facility_id) REFERENCES facilities(tenant_id,id),
 CHECK(length(trim(supplier_code))>0 AND length(trim(name))>0)
);

CREATE TABLE pharmacy_purchase_orders (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 supplier_id uuid NOT NULL, order_number text NOT NULL,
 status text NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','APPROVED','PARTIALLY_RECEIVED','RECEIVED','CANCELLED')),
 created_by uuid NOT NULL REFERENCES app_users(id), approved_by uuid REFERENCES app_users(id),
 approved_at timestamptz, created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,facility_id,id), UNIQUE(tenant_id,facility_id,order_number),
 FOREIGN KEY(tenant_id,facility_id,supplier_id) REFERENCES pharmacy_suppliers(tenant_id,facility_id,id),
 CHECK((status='DRAFT' AND approved_by IS NULL AND approved_at IS NULL) OR
       (status<>'DRAFT' AND status<>'CANCELLED' AND approved_by IS NOT NULL AND approved_at IS NOT NULL) OR status='CANCELLED')
);

CREATE TABLE pharmacy_purchase_order_lines (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 purchase_order_id uuid NOT NULL, medication_id uuid NOT NULL,
 ordered_quantity numeric(12,3) NOT NULL CHECK(ordered_quantity>0),
 received_quantity numeric(12,3) NOT NULL DEFAULT 0 CHECK(received_quantity>=0 AND received_quantity<=ordered_quantity),
 unit_cost numeric(14,2) NOT NULL CHECK(unit_cost>=0),
 UNIQUE(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,purchase_order_id) REFERENCES pharmacy_purchase_orders(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,medication_id) REFERENCES pharmacy_medications(tenant_id,facility_id,id)
);

CREATE TABLE pharmacy_goods_receipts (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 purchase_order_id uuid NOT NULL, receipt_number text NOT NULL, idempotency_key text NOT NULL,
 payload_fingerprint text NOT NULL, received_by uuid NOT NULL REFERENCES app_users(id),
 received_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,facility_id,id), UNIQUE(tenant_id,facility_id,receipt_number),
 UNIQUE(tenant_id,facility_id,idempotency_key),
 FOREIGN KEY(tenant_id,facility_id,purchase_order_id) REFERENCES pharmacy_purchase_orders(tenant_id,facility_id,id)
);
ALTER TABLE pharmacy_movements
 ADD CONSTRAINT uq_pharmacy_movement_scope UNIQUE(tenant_id,facility_id,id);

CREATE TABLE pharmacy_goods_receipt_lines (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 receipt_id uuid NOT NULL, purchase_order_line_id uuid NOT NULL, lot_id uuid NOT NULL,
 quantity numeric(12,3) NOT NULL CHECK(quantity>0), movement_id uuid NOT NULL,
 UNIQUE(tenant_id,facility_id,id), UNIQUE(tenant_id,facility_id,receipt_id,purchase_order_line_id,lot_id),
 FOREIGN KEY(tenant_id,facility_id,receipt_id) REFERENCES pharmacy_goods_receipts(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,purchase_order_line_id) REFERENCES pharmacy_purchase_order_lines(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,lot_id) REFERENCES pharmacy_lots(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,movement_id) REFERENCES pharmacy_movements(tenant_id,facility_id,id)
);

CREATE TABLE pharmacy_stock_transfers (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL,
 source_facility_id uuid NOT NULL, destination_facility_id uuid NOT NULL,
 source_lot_id uuid NOT NULL, destination_lot_id uuid NOT NULL,
 quantity numeric(12,3) NOT NULL CHECK(quantity>0),
 status text NOT NULL DEFAULT 'POSTED' CHECK(status='POSTED'),
 idempotency_key text NOT NULL, created_by uuid NOT NULL REFERENCES app_users(id),
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,id), UNIQUE(tenant_id,source_facility_id,idempotency_key),
 CHECK(source_facility_id<>destination_facility_id),
 FOREIGN KEY(tenant_id,source_facility_id) REFERENCES facilities(tenant_id,id),
 FOREIGN KEY(tenant_id,destination_facility_id) REFERENCES facilities(tenant_id,id),
 FOREIGN KEY(tenant_id,source_facility_id,source_lot_id) REFERENCES pharmacy_lots(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,destination_facility_id,destination_lot_id) REFERENCES pharmacy_lots(tenant_id,facility_id,id)
);

CREATE TABLE pharmacy_stocktakes (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 reference text NOT NULL, status text NOT NULL DEFAULT 'POSTED' CHECK(status='POSTED'),
 idempotency_key text NOT NULL, payload_fingerprint text NOT NULL, created_by uuid NOT NULL REFERENCES app_users(id),
 posted_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,facility_id,id), UNIQUE(tenant_id,facility_id,reference),
 UNIQUE(tenant_id,facility_id,idempotency_key),
 FOREIGN KEY(tenant_id,facility_id) REFERENCES facilities(tenant_id,id)
);
CREATE TABLE pharmacy_stocktake_lines (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 stocktake_id uuid NOT NULL, lot_id uuid NOT NULL,
 expected_quantity numeric(12,3) NOT NULL CHECK(expected_quantity>=0),
 counted_quantity numeric(12,3) NOT NULL CHECK(counted_quantity>=0),
 movement_id uuid,
 UNIQUE(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,stocktake_id) REFERENCES pharmacy_stocktakes(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,lot_id) REFERENCES pharmacy_lots(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,movement_id) REFERENCES pharmacy_movements(tenant_id,facility_id,id)
);

CREATE TABLE pharmacy_reconciliation_runs (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 status text NOT NULL CHECK(status IN ('CLEAN','DISCREPANCY')),
 lots_checked integer NOT NULL CHECK(lots_checked>=0), discrepancies integer NOT NULL CHECK(discrepancies>=0),
 created_by uuid NOT NULL REFERENCES app_users(id), created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id) REFERENCES facilities(tenant_id,id)
);
CREATE TABLE pharmacy_reconciliation_lines (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 run_id uuid NOT NULL, lot_id uuid NOT NULL,
 ledger_quantity numeric(12,3) NOT NULL, protected_quantity numeric(12,3) NOT NULL,
 difference numeric(12,3) NOT NULL,
 UNIQUE(tenant_id,facility_id,id), UNIQUE(tenant_id,facility_id,run_id,lot_id),
 FOREIGN KEY(tenant_id,facility_id,run_id) REFERENCES pharmacy_reconciliation_runs(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,lot_id) REFERENCES pharmacy_lots(tenant_id,facility_id,id)
);

DO $$ DECLARE t text; BEGIN
 FOREACH t IN ARRAY ARRAY[
  'pharmacy_suppliers','pharmacy_purchase_orders','pharmacy_purchase_order_lines',
  'pharmacy_goods_receipts','pharmacy_goods_receipt_lines','pharmacy_stock_transfers',
  'pharmacy_stocktakes','pharmacy_stocktake_lines','pharmacy_reconciliation_runs',
  'pharmacy_reconciliation_lines'
 ] LOOP
  EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY %I ON public.%I USING (tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK (tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid)',t||'_tenant_isolation',t);
 END LOOP;
END $$;

INSERT INTO permission_catalog(permission_key,description) VALUES
 ('pharmacy.supply','Manage pharmacy suppliers and purchase orders'),
 ('pharmacy.receive','Receive and post supplier deliveries'),
 ('pharmacy.transfer','Transfer stock between authorized facilities'),
 ('pharmacy.stocktake','Perform and post physical stocktakes'),
 ('pharmacy.reconcile','Run and inspect inventory reconciliation')
ON CONFLICT DO NOTHING;

CREATE INDEX pharmacy_po_worklist ON pharmacy_purchase_orders(tenant_id,facility_id,status,created_at);
CREATE INDEX pharmacy_receipt_po ON pharmacy_goods_receipts(tenant_id,facility_id,purchase_order_id);
CREATE INDEX pharmacy_transfer_destination ON pharmacy_stock_transfers(tenant_id,destination_facility_id,created_at);
CREATE INDEX pharmacy_reconciliation_history ON pharmacy_reconciliation_runs(tenant_id,facility_id,created_at DESC);
