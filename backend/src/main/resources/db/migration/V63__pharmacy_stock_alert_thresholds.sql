-- Phase 3: facility-configurable reorder thresholds and dynamic expiry/stock alerts.
CREATE TABLE public.pharmacy_reorder_levels (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 tenant_id uuid NOT NULL,
 facility_id uuid NOT NULL,
 medication_id uuid NOT NULL,
 minimum_on_hand_quantity numeric(12,3) NOT NULL DEFAULT 0 CHECK(minimum_on_hand_quantity>=0),
 near_expiry_days integer NOT NULL DEFAULT 30 CHECK(near_expiry_days BETWEEN 0 AND 365),
 updated_by uuid NOT NULL REFERENCES public.app_users(id),
 updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,facility_id,id),
 UNIQUE(tenant_id,facility_id,medication_id),
 FOREIGN KEY(tenant_id,facility_id,medication_id)
   REFERENCES public.pharmacy_medications(tenant_id,facility_id,id)
);
ALTER TABLE public.pharmacy_reorder_levels ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.pharmacy_reorder_levels FORCE ROW LEVEL SECURITY;
CREATE POLICY pharmacy_reorder_levels_tenant_isolation ON public.pharmacy_reorder_levels
 USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
 WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

INSERT INTO public.permission_catalog(permission_key,description)
VALUES('pharmacy.alerts','Configure and inspect pharmacy stock and expiry alerts')
ON CONFLICT DO NOTHING;
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'pharmacy.alerts' FROM public.tenant_roles WHERE role_key='PHARMACY_STOCK'
ON CONFLICT DO NOTHING;

CREATE INDEX pharmacy_reorder_levels_lookup
  ON public.pharmacy_reorder_levels(tenant_id,facility_id,medication_id);
