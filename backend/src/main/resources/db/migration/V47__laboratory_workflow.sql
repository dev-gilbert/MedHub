-- Phase 3: laboratory worklist, specimen and verified result provenance.
ALTER TABLE clinical_orders ADD CONSTRAINT uq_clinical_order_facility UNIQUE(tenant_id,facility_id,id);
CREATE TABLE lab_cases (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 tenant_id uuid NOT NULL, facility_id uuid NOT NULL, order_id uuid NOT NULL,
 status text NOT NULL DEFAULT 'REQUESTED' CHECK(status IN ('REQUESTED','COLLECTED','RECEIVED','REJECTED','FINAL')),
 specimen_reference text, collected_at timestamptz, received_at timestamptz,
 rejection_reason text, created_by uuid NOT NULL REFERENCES app_users(id),
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,facility_id,id), UNIQUE(tenant_id,facility_id,order_id),
 UNIQUE(tenant_id,facility_id,specimen_reference),
 FOREIGN KEY(tenant_id,facility_id,order_id) REFERENCES clinical_orders(tenant_id,facility_id,id)
);
CREATE TABLE lab_results (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 tenant_id uuid NOT NULL, facility_id uuid NOT NULL, case_id uuid NOT NULL,
 result_text text NOT NULL CHECK(length(trim(result_text))>0),
 entered_by uuid NOT NULL REFERENCES app_users(id), entered_at timestamptz NOT NULL DEFAULT now(),
 verified_by uuid NOT NULL REFERENCES app_users(id), verified_at timestamptz NOT NULL DEFAULT now(),
 amends_id uuid REFERENCES lab_results(id), amendment_reason text,
 CHECK(entered_by<>verified_by),
 CHECK(amends_id IS NULL OR length(trim(amendment_reason))>0),
 FOREIGN KEY(tenant_id,facility_id,case_id) REFERENCES lab_cases(tenant_id,facility_id,id)
);
CREATE UNIQUE INDEX lab_first_result ON lab_results(tenant_id,facility_id,case_id) WHERE amends_id IS NULL;
CREATE UNIQUE INDEX lab_result_successor ON lab_results(amends_id) WHERE amends_id IS NOT NULL;
CREATE TABLE lab_drafts (
 tenant_id uuid NOT NULL, facility_id uuid NOT NULL, case_id uuid NOT NULL,
 result_text text NOT NULL, entered_by uuid NOT NULL REFERENCES app_users(id),
 entered_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(tenant_id,facility_id,case_id),
 FOREIGN KEY(tenant_id,facility_id,case_id) REFERENCES lab_cases(tenant_id,facility_id,id)
);
CREATE FUNCTION public.lab_immutable_result() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Verified laboratory results are immutable'; END $$;
CREATE TRIGGER lab_result_immutable BEFORE UPDATE OR DELETE ON lab_results
 FOR EACH ROW EXECUTE FUNCTION public.lab_immutable_result();
DO $$ DECLARE t text; BEGIN
 FOREACH t IN ARRAY ARRAY['lab_cases','lab_results','lab_drafts'] LOOP
  EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY %I ON %I USING (tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK (tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid)',t||'_tenant_isolation',t);
 END LOOP;
END $$;
INSERT INTO permission_catalog(permission_key,description) VALUES
 ('lab.read','Read laboratory worklist and results'),
 ('lab.specimen','Manage laboratory specimen lifecycle'),
 ('lab.enter','Enter laboratory result drafts'),
 ('lab.verify','Independently verify laboratory results')
ON CONFLICT DO NOTHING;
INSERT INTO tenant_role_permissions(tenant_id,role_id,permission_key)
 SELECT r.tenant_id,r.id,p.permission_key FROM tenant_roles r
 JOIN (VALUES ('CLINICIAN','lab.read')) p(role_key,permission_key) ON p.role_key=r.role_key
 ON CONFLICT DO NOTHING;
-- New laboratory roles require explicit facility-level assignment.
