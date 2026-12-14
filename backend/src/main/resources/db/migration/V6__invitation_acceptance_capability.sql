-- Phase 1.3 foundation: invitation grant scope and a narrowly scoped token capability resolver.
-- The capability table is deliberately not tenant-readable by medhub_app. The
-- only runtime operation is resolving an unguessable SHA-256 token hash to the
-- invitation and tenant IDs, after which normal tenant RLS applies.

ALTER TABLE tenant_invitations
    ADD COLUMN invited_role_id UUID,
    ADD COLUMN invited_facility_id UUID;

ALTER TABLE tenant_invitations
    ADD CONSTRAINT fk_invitation_role
        FOREIGN KEY (tenant_id, invited_role_id)
        REFERENCES tenant_roles (tenant_id, id),
    ADD CONSTRAINT fk_invitation_facility
        FOREIGN KEY (tenant_id, invited_facility_id)
        REFERENCES facilities (tenant_id, id);

CREATE FUNCTION medhub_validate_invitation_grant() RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
    role_scope VARCHAR(20);
BEGIN
    -- Legacy invitations created before Phase 1.3 remain visible to tenant
    -- administrators but cannot be accepted because they have no approved grant.
    IF NEW.invited_role_id IS NULL THEN
        RETURN NEW;
    END IF;

    SELECT scope INTO role_scope
      FROM tenant_roles
     WHERE tenant_id = NEW.tenant_id
       AND id = NEW.invited_role_id
       AND is_active = TRUE;

    IF role_scope IS NULL THEN
        RAISE EXCEPTION 'Invitation role is missing or inactive';
    END IF;

    IF role_scope = 'ORGANIZATION' AND NEW.invited_facility_id IS NOT NULL THEN
        RAISE EXCEPTION 'Organization-scoped invitation roles cannot target a facility';
    END IF;

    IF role_scope = 'FACILITY' AND NEW.invited_facility_id IS NULL THEN
        RAISE EXCEPTION 'Facility-scoped invitation roles require a facility';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_validate_invitation_grant
    BEFORE INSERT OR UPDATE OF tenant_id, invited_role_id, invited_facility_id
    ON tenant_invitations
    FOR EACH ROW EXECUTE FUNCTION medhub_validate_invitation_grant();

-- Private lookup index. The runtime role receives no direct table privileges.
-- A trigger owned by the migration role maintains it when an invitation is
-- inserted, its token hash changes, or it is deleted.
CREATE TABLE medhub_invitation_capabilities (
    token_hash CHAR(64) PRIMARY KEY,
    invitation_id UUID NOT NULL UNIQUE,
    tenant_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

REVOKE ALL ON TABLE medhub_invitation_capabilities FROM PUBLIC, medhub_app;

CREATE FUNCTION medhub_sync_invitation_capability() RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, public
AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        DELETE FROM public.medhub_invitation_capabilities
         WHERE invitation_id = OLD.id;
        RETURN OLD;
    END IF;

    INSERT INTO public.medhub_invitation_capabilities (token_hash, invitation_id, tenant_id)
    VALUES (NEW.token_hash, NEW.id, NEW.tenant_id)
    ON CONFLICT (token_hash) DO UPDATE
       SET invitation_id = EXCLUDED.invitation_id,
           tenant_id = EXCLUDED.tenant_id;

    RETURN NEW;
END;
$$;

REVOKE ALL ON FUNCTION medhub_sync_invitation_capability() FROM PUBLIC, medhub_app;

CREATE TRIGGER trg_sync_invitation_capability
    AFTER INSERT OR UPDATE OF token_hash, tenant_id OR DELETE
    ON tenant_invitations
    FOR EACH ROW EXECUTE FUNCTION medhub_sync_invitation_capability();

-- Backfill any invitations that existed before this migration.
INSERT INTO medhub_invitation_capabilities (token_hash, invitation_id, tenant_id)
SELECT token_hash, id, tenant_id
  FROM tenant_invitations
ON CONFLICT (token_hash) DO NOTHING;

-- This function accepts only a high-entropy token hash. It cannot be used as a
-- tenant selector or to query arbitrary invitation/user information.
CREATE FUNCTION medhub_resolve_invitation_capability(p_token_hash TEXT)
RETURNS TABLE (invitation_id UUID, tenant_id UUID)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = pg_catalog, public
AS $$
    SELECT capability.invitation_id, capability.tenant_id
      FROM public.medhub_invitation_capabilities capability
     WHERE capability.token_hash = p_token_hash::CHAR(64)
$$;

REVOKE ALL ON FUNCTION medhub_resolve_invitation_capability(TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION medhub_resolve_invitation_capability(TEXT) TO medhub_app;

CREATE UNIQUE INDEX uq_active_membership_role_scope
    ON membership_role_assignments (
        tenant_id,
        membership_id,
        role_id,
        COALESCE(facility_id, '00000000-0000-0000-0000-000000000000'::UUID)
    )
    WHERE revoked_at IS NULL;
