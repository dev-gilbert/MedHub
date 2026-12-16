-- Immutable service/tariff snapshots. Orders and invoice lines retain the
-- exact catalog version used when they were created.

ALTER TABLE public.service_catalog
  ADD CONSTRAINT uq_service_catalog_tenant_facility_id UNIQUE(tenant_id,facility_id,id);

CREATE TABLE public.service_catalog_versions (
  id UUID NOT NULL DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  service_id UUID NOT NULL,
  version_number INTEGER NOT NULL CHECK(version_number>0),
  service_code VARCHAR(60) NOT NULL,
  display_name VARCHAR(180) NOT NULL,
  description TEXT,
  category VARCHAR(40) NOT NULL CHECK(category IN ('CONSULTATION','PROCEDURE','LABORATORY','IMAGING','OTHER')),
  default_price NUMERIC(14,2) NOT NULL CHECK(default_price>=0),
  currency CHAR(3) NOT NULL,
  billing_policy VARCHAR(12) NOT NULL CHECK(billing_policy IN ('PREPAID','POSTPAID')),
  requires_order BOOLEAN NOT NULL,
  effective_from TIMESTAMPTZ NOT NULL DEFAULT now(),
  effective_until TIMESTAMPTZ,
  change_reason VARCHAR(2000) NOT NULL,
  created_by UUID REFERENCES public.app_users(id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY(tenant_id,id),
  UNIQUE(tenant_id,facility_id,service_id,version_number),
  UNIQUE(tenant_id,facility_id,service_id,id),
  UNIQUE(tenant_id,service_id,id),
  FOREIGN KEY(tenant_id,facility_id,service_id)
    REFERENCES public.service_catalog(tenant_id,facility_id,id),
  CHECK(effective_until IS NULL OR effective_until>=effective_from)
);

ALTER TABLE public.service_catalog_versions ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.service_catalog_versions FORCE ROW LEVEL SECURITY;
CREATE POLICY service_catalog_versions_tenant_isolation ON public.service_catalog_versions
 USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
 WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

-- Baseline version 1 preserves the currently deployed catalog snapshot.
INSERT INTO public.service_catalog_versions(
  tenant_id,facility_id,service_id,version_number,service_code,display_name,description,
  category,default_price,currency,billing_policy,requires_order,effective_from,change_reason,created_by
)
SELECT tenant_id,facility_id,id,1,service_code,display_name,description,category,default_price,
  currency,billing_policy,requires_order,created_at,'BASELINE_CATALOG_VERSION',NULL
FROM public.service_catalog;

ALTER TABLE public.clinical_orders ADD COLUMN service_version_id UUID;
UPDATE public.clinical_orders o SET service_version_id=v.id
  FROM public.service_catalog_versions v
 WHERE v.tenant_id=o.tenant_id AND v.facility_id=o.facility_id
   AND v.service_id=o.service_id AND v.version_number=1;
ALTER TABLE public.clinical_orders ALTER COLUMN service_version_id SET NOT NULL;
ALTER TABLE public.clinical_orders
  ADD CONSTRAINT fk_clinical_order_service_version
  FOREIGN KEY(tenant_id,facility_id,service_id,service_version_id)
  REFERENCES public.service_catalog_versions(tenant_id,facility_id,service_id,id);

ALTER TABLE public.invoice_lines ADD COLUMN service_version_id UUID;
UPDATE public.invoice_lines l SET service_version_id=v.id
  FROM public.invoices i, public.service_catalog_versions v
 WHERE i.tenant_id=l.tenant_id AND i.id=l.invoice_id
   AND l.service_id=v.service_id AND v.tenant_id=l.tenant_id
   AND v.facility_id=i.facility_id AND v.version_number=1
   AND l.service_id IS NOT NULL;
ALTER TABLE public.invoice_lines
  ADD CONSTRAINT fk_invoice_line_service_version
  FOREIGN KEY(tenant_id,service_id,service_version_id)
  REFERENCES public.service_catalog_versions(tenant_id,service_id,id),
  ADD CONSTRAINT ck_invoice_line_service_version_pair
  CHECK((service_id IS NULL)=(service_version_id IS NULL));

CREATE FUNCTION public.medhub_protect_service_catalog_version() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN
    RAISE EXCEPTION 'Service catalog versions are immutable and cannot be deleted';
  END IF;
  IF OLD.effective_until IS NULL AND NEW.effective_until IS NOT NULL
     AND NEW.effective_until>=OLD.effective_from
     AND NEW.id=OLD.id
     AND NEW.tenant_id=OLD.tenant_id
     AND NEW.facility_id=OLD.facility_id
     AND NEW.service_id=OLD.service_id
     AND NEW.version_number=OLD.version_number
     AND NEW.service_code=OLD.service_code
     AND NEW.display_name=OLD.display_name
     AND NEW.description IS NOT DISTINCT FROM OLD.description
     AND NEW.category=OLD.category
     AND NEW.default_price=OLD.default_price
     AND NEW.currency=OLD.currency
     AND NEW.billing_policy=OLD.billing_policy
     AND NEW.requires_order=OLD.requires_order
     AND NEW.effective_from=OLD.effective_from
     AND NEW.change_reason=OLD.change_reason
     AND NEW.created_by IS NOT DISTINCT FROM OLD.created_by
     AND NEW.created_at=OLD.created_at THEN
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'Service catalog version facts are immutable';
END $$;

CREATE TRIGGER trg_service_catalog_version_immutable
BEFORE UPDATE OR DELETE ON public.service_catalog_versions
FOR EACH ROW EXECUTE FUNCTION public.medhub_protect_service_catalog_version();
