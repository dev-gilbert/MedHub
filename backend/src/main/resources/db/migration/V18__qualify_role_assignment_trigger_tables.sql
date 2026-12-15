-- Trigger functions inherit the caller's search_path. The trusted onboarding
-- function intentionally uses a restricted path, so this trigger must qualify
-- its tenant tables rather than assuming public is on the caller's path.
CREATE OR REPLACE FUNCTION public.medhub_validate_role_assignment() RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, public, pg_temp
AS $$
DECLARE
    role_scope VARCHAR(20);
BEGIN
    SELECT scope INTO role_scope
      FROM public.tenant_roles
     WHERE tenant_id = NEW.tenant_id
       AND id = NEW.role_id
       AND is_active = TRUE;

    IF role_scope IS NULL THEN
        RAISE EXCEPTION 'Role is missing or inactive';
    END IF;

    IF role_scope = 'ORGANIZATION' AND NEW.facility_id IS NOT NULL THEN
        RAISE EXCEPTION 'Organization-scoped roles cannot target a facility';
    END IF;

    IF role_scope = 'FACILITY' THEN
        IF NEW.facility_id IS NULL THEN
            RAISE EXCEPTION 'Facility-scoped roles require a facility';
        END IF;

        IF NOT EXISTS (
            SELECT 1
              FROM public.facility_memberships fm
             WHERE fm.tenant_id = NEW.tenant_id
               AND fm.facility_id = NEW.facility_id
               AND fm.membership_id = NEW.membership_id
        ) THEN
            RAISE EXCEPTION 'User must be a member of the target facility';
        END IF;
    END IF;

    RETURN NEW;
END;
$$;
