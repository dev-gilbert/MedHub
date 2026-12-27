-- Only pharmacy staff with the dedicated pharmacist permission may approve or attest restocking.
INSERT INTO public.permission_catalog(permission_key,description)
VALUES('pharmacy.return.policy.approve','Approve facility return policies and independently attest returned stock restocking')
ON CONFLICT DO NOTHING;
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'pharmacy.return.policy.approve' FROM public.tenant_roles WHERE role_key='PHARMACIST'
ON CONFLICT DO NOTHING;

CREATE OR REPLACE FUNCTION public.medhub_seed_phase3_governance_permissions()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.role_key='LAB_VERIFIER' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    VALUES(NEW.tenant_id,NEW.id,'lab.integration.manage') ON CONFLICT DO NOTHING;
  END IF;
  IF NEW.role_key='ORGANIZATION_OWNER' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    VALUES(NEW.tenant_id,NEW.id,'lab.critical.escalation.manage') ON CONFLICT DO NOTHING;
  END IF;
  IF NEW.role_key IN ('CLINICIAN','PHARMACIST','ORGANIZATION_OWNER') THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    VALUES(NEW.tenant_id,NEW.id,'pharmacy.safety.manage') ON CONFLICT DO NOTHING;
  END IF;
  IF NEW.role_key='PHARMACIST' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    VALUES
      (NEW.tenant_id,NEW.id,'pharmacy.return'),
      (NEW.tenant_id,NEW.id,'pharmacy.return.policy.approve')
    ON CONFLICT DO NOTHING;
  END IF;
  RETURN NEW;
END $$;
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'pharmacy.return' FROM public.tenant_roles WHERE role_key='PHARMACIST'
ON CONFLICT DO NOTHING;
