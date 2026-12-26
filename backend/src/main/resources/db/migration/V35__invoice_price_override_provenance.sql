-- Explicit, attributable price overrides on invoice lines.
ALTER TABLE public.invoice_lines
  ADD COLUMN price_override_reason VARCHAR(2000),
  ADD COLUMN price_overridden_by UUID REFERENCES public.app_users(id);

UPDATE public.invoice_lines l
   SET price_override_reason='LEGACY_OVERRIDE_REASON_NOT_RECORDED',
       price_overridden_by=i.created_by
  FROM public.invoices i, public.service_catalog_versions v
 WHERE i.tenant_id=l.tenant_id AND i.id=l.invoice_id
   AND v.tenant_id=l.tenant_id AND v.service_id=l.service_id AND v.id=l.service_version_id
   AND l.unit_price<>v.default_price;

ALTER TABLE public.invoice_lines
  ADD CONSTRAINT ck_invoice_line_price_override_pair
  CHECK(
    (price_override_reason IS NULL AND price_overridden_by IS NULL)
    OR (price_override_reason IS NOT NULL AND length(btrim(price_override_reason))>=5 AND price_overridden_by IS NOT NULL)
  );
