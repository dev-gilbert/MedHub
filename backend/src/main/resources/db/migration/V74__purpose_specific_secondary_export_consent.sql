-- Phase 3 privacy: explicitly distinguish operational exports from secondary-use exports.
ALTER TABLE public.report_export_requests
  ADD COLUMN processing_purpose_code TEXT NOT NULL DEFAULT 'OPERATIONAL'
  CHECK(processing_purpose_code IN ('OPERATIONAL','RESEARCH'));

INSERT INTO public.permission_catalog(permission_key,description)
VALUES ('report.export.secondary-use','Request secondary-use patient exports with current purpose-specific consent')
ON CONFLICT(permission_key) DO NOTHING;

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'report.export.secondary-use'
FROM public.tenant_roles
WHERE role_key='FACILITY_ADMIN' AND is_system_template=TRUE
ON CONFLICT DO NOTHING;

CREATE OR REPLACE FUNCTION public.medhub_seed_secondary_export_permission()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.role_key='FACILITY_ADMIN' AND NEW.is_system_template=TRUE THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    VALUES(NEW.tenant_id,NEW.id,'report.export.secondary-use')
    ON CONFLICT DO NOTHING;
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_seed_secondary_export_permission
  AFTER INSERT ON public.tenant_roles
  FOR EACH ROW EXECUTE FUNCTION public.medhub_seed_secondary_export_permission();
