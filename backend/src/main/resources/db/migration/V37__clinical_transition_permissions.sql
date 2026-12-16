-- Granular clinical workflow actions. The server authorizes each transition
-- separately from creating or reading the resource.
INSERT INTO public.permission_catalog(permission_key,description) VALUES
 ('encounter.start','Move an open encounter into active care'),
 ('encounter.close','Complete a clinically documented encounter'),
 ('encounter.cancel','Cancel an encounter with reason'),
 ('order.authorize','Authorize a requested clinical order'),
 ('order.schedule','Schedule an authorized clinical order'),
 ('order.start','Start a clinical order after its billing gate'),
 ('order.complete','Complete an in-progress clinical order'),
 ('order.reject','Reject a requested clinical order with reason')
ON CONFLICT(permission_key) DO NOTHING;

CREATE FUNCTION public.medhub_seed_clinical_transition_permissions() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.role_key='CLINICIAN' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key
      FROM unnest(ARRAY[
        'encounter.start','encounter.close','encounter.cancel',
        'order.authorize','order.schedule','order.start','order.complete','order.reject'
      ]::TEXT[]) p(permission_key)
    ON CONFLICT DO NOTHING;
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_seed_clinical_transition_permissions
AFTER INSERT ON public.tenant_roles
FOR EACH ROW EXECUTE FUNCTION public.medhub_seed_clinical_transition_permissions();

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT r.tenant_id,r.id,p.permission_key
  FROM public.tenant_roles r
 CROSS JOIN unnest(ARRAY[
   'encounter.start','encounter.close','encounter.cancel',
   'order.authorize','order.schedule','order.start','order.complete','order.reject'
 ]::TEXT[]) p(permission_key)
 WHERE r.role_key='CLINICIAN'
ON CONFLICT DO NOTHING;
