-- Facility-scoped pharmacy and immutable stock ledger.
CREATE TABLE pharmacy_medications (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 code text NOT NULL, name text NOT NULL, strength text NOT NULL, unit text NOT NULL,
 active boolean NOT NULL DEFAULT true, created_by uuid NOT NULL REFERENCES app_users(id),
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,facility_id,id), UNIQUE(tenant_id,facility_id,code),
 FOREIGN KEY(tenant_id,facility_id) REFERENCES facilities(tenant_id,id)
);
CREATE TABLE pharmacy_prescriptions (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 patient_id uuid NOT NULL, encounter_id uuid NOT NULL, medication_id uuid NOT NULL,
 quantity numeric(12,3) NOT NULL CHECK(quantity>0), instructions text NOT NULL CHECK(length(trim(instructions))>0),
 prescribed_by uuid NOT NULL REFERENCES app_users(id), prescribed_at timestamptz NOT NULL DEFAULT now(),
 status text NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','APPROVED','REJECTED','DISPENSED')),
 reviewed_by uuid REFERENCES app_users(id), reviewed_at timestamptz, review_note text,
 UNIQUE(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,encounter_id) REFERENCES encounters(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,medication_id) REFERENCES pharmacy_medications(tenant_id,facility_id,id),
 CHECK(reviewed_by IS NULL OR reviewed_by<>prescribed_by),
 CHECK((status='PENDING' AND reviewed_by IS NULL AND reviewed_at IS NULL) OR
       (status<>'PENDING' AND reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL AND review_note IS NOT NULL))
);
CREATE TABLE pharmacy_lots (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 medication_id uuid NOT NULL, lot_number text NOT NULL, expiry_date date NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,facility_id,id), UNIQUE(tenant_id,facility_id,medication_id,lot_number),
 FOREIGN KEY(tenant_id,facility_id,medication_id) REFERENCES pharmacy_medications(tenant_id,facility_id,id)
);
CREATE TABLE pharmacy_movements (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, facility_id uuid NOT NULL,
 lot_id uuid NOT NULL, kind text NOT NULL CHECK(kind IN ('RECEIPT','DISPENSE','ADJUST_IN','ADJUST_OUT')),
 quantity numeric(12,3) NOT NULL CHECK(quantity>0), prescription_id uuid,
 reason text NOT NULL CHECK(length(trim(reason))>0), idempotency_key text NOT NULL,
 created_by uuid NOT NULL REFERENCES app_users(id), created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,facility_id,idempotency_key),
 FOREIGN KEY(tenant_id,facility_id,lot_id) REFERENCES pharmacy_lots(tenant_id,facility_id,id),
 FOREIGN KEY(tenant_id,facility_id,prescription_id) REFERENCES pharmacy_prescriptions(tenant_id,facility_id,id),
 CHECK((kind='DISPENSE')=(prescription_id IS NOT NULL))
);
CREATE UNIQUE INDEX pharmacy_one_dispense ON pharmacy_movements(tenant_id,facility_id,prescription_id) WHERE kind='DISPENSE';
CREATE INDEX pharmacy_ledger_lot ON pharmacy_movements(tenant_id,facility_id,lot_id);
CREATE FUNCTION public.pharmacy_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Pharmacy ledger is append-only'; END $$;
CREATE TRIGGER pharmacy_ledger_immutable BEFORE UPDATE OR DELETE ON pharmacy_movements
 FOR EACH ROW EXECUTE FUNCTION public.pharmacy_immutable();
DO $$ DECLARE t text; BEGIN
 FOREACH t IN ARRAY ARRAY['pharmacy_medications','pharmacy_prescriptions','pharmacy_lots','pharmacy_movements'] LOOP
 EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
 EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
 EXECUTE format('CREATE POLICY %I ON %I USING (tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK (tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid)',t||'_tenant_isolation',t);
 END LOOP;
END $$;
INSERT INTO permission_catalog(permission_key,description) VALUES
 ('pharmacy.read','Read pharmacy worklist and stock'),
 ('pharmacy.catalog','Manage medication catalog and lots'),
 ('pharmacy.prescribe','Create prescriptions'),
 ('pharmacy.review','Review prescriptions independently'),
 ('pharmacy.dispense','Dispense approved prescriptions'),
 ('pharmacy.stock','Record stock receipts and adjustments')
 ON CONFLICT DO NOTHING;
INSERT INTO tenant_role_permissions(tenant_id,role_id,permission_key)
 SELECT r.tenant_id,r.id,p.permission_key FROM tenant_roles r
 JOIN (VALUES ('CLINICIAN','pharmacy.prescribe'),('CLINICIAN','pharmacy.read')) p(role_key,permission_key)
 ON p.role_key=r.role_key ON CONFLICT DO NOTHING;
