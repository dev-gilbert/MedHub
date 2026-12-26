-- Extend pharmacy stock-manager templates to cover procurement and inventory control.
CREATE OR REPLACE FUNCTION public.medhub_seed_pharmacy_roles()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.role_key='ORGANIZATION_OWNER' THEN
    INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
    VALUES
      (NEW.tenant_id,'PHARMACIST','Pharmacist','Review and dispense prescriptions','FACILITY',true,true),
      (NEW.tenant_id,'PHARMACY_STOCK','Pharmacy stock manager','Manage suppliers, procurement and inventory controls','FACILITY',true,true)
    ON CONFLICT(tenant_id,role_key) DO NOTHING;
  ELSIF NEW.role_key='PHARMACIST' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p FROM unnest(ARRAY[
      'pharmacy.read','pharmacy.review','pharmacy.dispense'
    ]::text[]) p ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='PHARMACY_STOCK' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p FROM unnest(ARRAY[
      'pharmacy.read','pharmacy.catalog','pharmacy.stock','pharmacy.supply',
      'pharmacy.receive','pharmacy.transfer','pharmacy.stocktake','pharmacy.reconcile'
    ]::text[]) p ON CONFLICT DO NOTHING;
  END IF;
  RETURN NEW;
END $$;

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT r.tenant_id,r.id,p.permission_key
FROM public.tenant_roles r
CROSS JOIN (VALUES
  ('pharmacy.read'),('pharmacy.catalog'),('pharmacy.stock'),('pharmacy.supply'),
  ('pharmacy.receive'),('pharmacy.transfer'),('pharmacy.stocktake'),('pharmacy.reconcile')
) p(permission_key)
WHERE r.role_key='PHARMACY_STOCK'
ON CONFLICT DO NOTHING;
