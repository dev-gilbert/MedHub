-- Facility administrators need read-only organization context and scoped
-- membership administration to operate the facility administration workspace.
-- The trigger also applies these permissions to future onboarding-created roles.

INSERT INTO tenant_role_permissions (tenant_id, role_id, permission_key)
SELECT tenant_id, id, 'organization.read'
  FROM tenant_roles
 WHERE role_key = 'FACILITY_ADMIN'
   AND is_system_template = TRUE
ON CONFLICT DO NOTHING;

INSERT INTO tenant_role_permissions (tenant_id, role_id, permission_key)
SELECT tenant_id, id, 'membership.manage'
  FROM tenant_roles
 WHERE role_key = 'FACILITY_ADMIN'
   AND is_system_template = TRUE
ON CONFLICT DO NOTHING;

CREATE FUNCTION medhub_seed_facility_admin_permissions()
RETURNS TRIGGER
LANGUAGE plpgsql
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF NEW.role_key = 'FACILITY_ADMIN' AND NEW.is_system_template = TRUE THEN
        INSERT INTO public.tenant_role_permissions (tenant_id, role_id, permission_key)
        VALUES
            (NEW.tenant_id, NEW.id, 'organization.read'),
            (NEW.tenant_id, NEW.id, 'membership.manage')
        ON CONFLICT DO NOTHING;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_seed_facility_admin_permissions
AFTER INSERT ON tenant_roles
FOR EACH ROW
EXECUTE FUNCTION medhub_seed_facility_admin_permissions();

COMMENT ON FUNCTION medhub_seed_facility_admin_permissions()
IS 'Adds only read-only organization context and facility-scoped membership management to the built-in facility administrator template.';
