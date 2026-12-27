-- Ensure Phase 3 governance permissions are seeded for organizations created after these migrations.
CREATE OR REPLACE FUNCTION public.medhub_seed_phase3_governance_permissions()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.role_key='LAB_VERIFIER' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    VALUES(NEW.tenant_id,NEW.id,'lab.integration.manage')
    ON CONFLICT DO NOTHING;
  END IF;
  IF NEW.role_key='ORGANIZATION_OWNER' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    VALUES(NEW.tenant_id,NEW.id,'lab.critical.escalation.manage')
    ON CONFLICT DO NOTHING;
  END IF;
  IF NEW.role_key IN ('CLINICIAN','PHARMACIST','ORGANIZATION_OWNER') THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    VALUES(NEW.tenant_id,NEW.id,'pharmacy.safety.manage')
    ON CONFLICT DO NOTHING;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_seed_phase3_governance_permissions
  AFTER INSERT ON public.tenant_roles
  FOR EACH ROW EXECUTE FUNCTION public.medhub_seed_phase3_governance_permissions();

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'lab.integration.manage' FROM public.tenant_roles WHERE role_key='LAB_VERIFIER'
ON CONFLICT DO NOTHING;
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'lab.critical.escalation.manage' FROM public.tenant_roles WHERE role_key='ORGANIZATION_OWNER'
ON CONFLICT DO NOTHING;
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'pharmacy.safety.manage' FROM public.tenant_roles
WHERE role_key IN ('CLINICIAN','PHARMACIST','ORGANIZATION_OWNER')
ON CONFLICT DO NOTHING;
