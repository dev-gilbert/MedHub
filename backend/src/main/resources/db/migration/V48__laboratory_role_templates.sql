-- Facility-scoped laboratory staff templates, for existing and new organizations.
CREATE FUNCTION public.medhub_seed_lab_roles() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.role_key='ORGANIZATION_OWNER' THEN
  INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
  VALUES (NEW.tenant_id,'LAB_TECHNICIAN','Laboratory technician','Collect specimens and enter results','FACILITY',true,true),
         (NEW.tenant_id,'LAB_VERIFIER','Laboratory verifier','Independently verify laboratory results','FACILITY',true,true)
  ON CONFLICT(tenant_id,role_key) DO NOTHING;
 ELSIF NEW.role_key IN ('LAB_TECHNICIAN','LAB_VERIFIER') THEN
  INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
  SELECT NEW.tenant_id,NEW.id,p FROM unnest(CASE WHEN NEW.role_key='LAB_TECHNICIAN'
   THEN ARRAY['lab.read','lab.specimen','lab.enter']::text[]
   ELSE ARRAY['lab.read','lab.verify']::text[] END) p ON CONFLICT DO NOTHING;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER trg_seed_lab_roles AFTER INSERT ON public.tenant_roles
 FOR EACH ROW EXECUTE FUNCTION public.medhub_seed_lab_roles();
INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
 SELECT r.tenant_id,t.role_key,t.name,t.description,'FACILITY',true,true
 FROM public.tenant_roles r CROSS JOIN (VALUES
 ('LAB_TECHNICIAN','Laboratory technician','Collect specimens and enter results'),
 ('LAB_VERIFIER','Laboratory verifier','Independently verify laboratory results')
 ) t(role_key,name,description) WHERE r.role_key='ORGANIZATION_OWNER'
 ON CONFLICT(tenant_id,role_key) DO NOTHING;
-- Governance assigns staff roles using existing clinical-template assignment authority.
