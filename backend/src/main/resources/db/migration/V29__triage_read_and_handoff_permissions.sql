-- Phase 2.6: explicit read and acknowledgement permissions for clinical handoffs.
INSERT INTO permission_catalog(permission_key,description) VALUES
 ('triage.read','Read triage observations and handoff history'),
 ('triage.handoff.acknowledge','Acknowledge an assigned clinical handoff')
ON CONFLICT(permission_key) DO NOTHING;

CREATE FUNCTION medhub_seed_triage_read_permissions() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.role_key IN ('TRIAGE_NURSE','CLINICIAN') THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key
      FROM unnest(ARRAY['triage.read','triage.handoff.acknowledge']::TEXT[]) p(permission_key)
    ON CONFLICT DO NOTHING;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_seed_triage_read_permissions
AFTER INSERT ON public.tenant_roles
FOR EACH ROW EXECUTE FUNCTION medhub_seed_triage_read_permissions();

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT r.tenant_id,r.id,p.permission_key
  FROM public.tenant_roles r
 CROSS JOIN unnest(ARRAY['triage.read','triage.handoff.acknowledge']::TEXT[]) p(permission_key)
 WHERE r.role_key IN ('TRIAGE_NURSE','CLINICIAN')
ON CONFLICT DO NOTHING;
