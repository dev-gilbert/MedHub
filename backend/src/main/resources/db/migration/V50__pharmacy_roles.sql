-- Facility pharmacy role templates; assignments remain explicit.
CREATE FUNCTION public.medhub_seed_pharmacy_roles() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.role_key='ORGANIZATION_OWNER' THEN
  INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
  VALUES (NEW.tenant_id,'PHARMACIST','Pharmacist','Review and dispense prescriptions','FACILITY',true,true),
   (NEW.tenant_id,'PHARMACY_STOCK','Pharmacy stock manager','Manage medication catalog and stock','FACILITY',true,true)
  ON CONFLICT(tenant_id,role_key) DO NOTHING;
 ELSIF NEW.role_key IN ('PHARMACIST','PHARMACY_STOCK') THEN
  INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
  SELECT NEW.tenant_id,NEW.id,p FROM unnest(CASE WHEN NEW.role_key='PHARMACIST'
   THEN ARRAY['pharmacy.read','pharmacy.review','pharmacy.dispense']::text[]
   ELSE ARRAY['pharmacy.read','pharmacy.catalog','pharmacy.stock']::text[] END) p ON CONFLICT DO NOTHING;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER trg_seed_pharmacy_roles AFTER INSERT ON public.tenant_roles
 FOR EACH ROW EXECUTE FUNCTION public.medhub_seed_pharmacy_roles();
INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
 SELECT r.tenant_id,t.role_key,t.name,t.description,'FACILITY',true,true
 FROM public.tenant_roles r CROSS JOIN (VALUES
 ('PHARMACIST','Pharmacist','Review and dispense prescriptions'),
 ('PHARMACY_STOCK','Pharmacy stock manager','Manage medication catalog and stock')
 ) t(role_key,name,description) WHERE r.role_key='ORGANIZATION_OWNER'
 ON CONFLICT(tenant_id,role_key) DO NOTHING;
