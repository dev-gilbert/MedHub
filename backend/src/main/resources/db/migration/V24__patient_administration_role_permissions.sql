-- Apply the same bounded patient-administration template grants to roles
-- created by the trusted organization-onboarding capability after migration.
CREATE FUNCTION medhub_seed_patient_admin_role_permissions() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.role_key='ORGANIZATION_OWNER' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key FROM unnest(ARRAY[
      'patient.read','patient.register','patient.identifier.manage',
      'patient.duplicate.review','patient.access.manage','patient.merge'
    ]::TEXT[]) AS p(permission_key) ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='FACILITY_ADMIN' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key FROM unnest(ARRAY[
      'patient.read','patient.register','patient.identifier.manage','patient.duplicate.review'
    ]::TEXT[]) AS p(permission_key) ON CONFLICT DO NOTHING;
  END IF;
  RETURN NEW;
END;
$$;

CREATE TRIGGER trg_seed_patient_admin_role_permissions
AFTER INSERT ON public.tenant_roles
FOR EACH ROW EXECUTE FUNCTION medhub_seed_patient_admin_role_permissions();
-- Phase 2: grant the patient-administration baseline to existing approved
-- tenant role templates. Clinical encounter permissions are deliberately not
-- included in either administrative template.
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT role.tenant_id, role.id, granted.permission_key
  FROM tenant_roles role
 CROSS JOIN unnest(ARRAY[
   'patient.read',
   'patient.register',
   'patient.identifier.manage',
   'patient.duplicate.review',
   'patient.access.manage',
   'patient.merge'
 ]::TEXT[]) AS granted(permission_key)
 WHERE role.role_key='ORGANIZATION_OWNER'
ON CONFLICT DO NOTHING;

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT role.tenant_id, role.id, granted.permission_key
  FROM tenant_roles role
 CROSS JOIN unnest(ARRAY[
   'patient.read',
   'patient.register',
   'patient.identifier.manage',
   'patient.duplicate.review'
 ]::TEXT[]) AS granted(permission_key)
 WHERE role.role_key='FACILITY_ADMIN'
ON CONFLICT DO NOTHING;
