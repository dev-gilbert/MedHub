-- Consume invitation capabilities when their invitation leaves PENDING.
-- This keeps accepted, expired and revoked tokens out of the private lookup index.

CREATE OR REPLACE FUNCTION medhub_sync_invitation_capability() RETURNS trigger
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

    IF NEW.status <> 'PENDING' THEN
        DELETE FROM public.medhub_invitation_capabilities
         WHERE invitation_id = NEW.id;
        RETURN NEW;
    END IF;

    INSERT INTO public.medhub_invitation_capabilities (token_hash, invitation_id, tenant_id)
    VALUES (NEW.token_hash, NEW.id, NEW.tenant_id)
    ON CONFLICT (token_hash) DO UPDATE
       SET invitation_id = EXCLUDED.invitation_id,
           tenant_id = EXCLUDED.tenant_id;

    RETURN NEW;
END;
$$;

DROP TRIGGER trg_sync_invitation_capability ON tenant_invitations;

CREATE TRIGGER trg_sync_invitation_capability
    AFTER INSERT OR UPDATE OF token_hash, tenant_id, status OR DELETE
    ON tenant_invitations
    FOR EACH ROW EXECUTE FUNCTION medhub_sync_invitation_capability();

DELETE FROM medhub_invitation_capabilities capability
 USING tenant_invitations invitation
 WHERE invitation.id = capability.invitation_id
   AND invitation.status <> 'PENDING';
