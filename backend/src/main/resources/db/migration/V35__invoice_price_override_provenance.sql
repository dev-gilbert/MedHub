-- Explicit, attributable price overrides on invoice lines.
ALTER TABLE public.invoice_lines
  ADD COLUMN price_override_reason VARCHAR(2000),
  ADD COLUMN price_overridden_by UUID REFERENCES public.app_users(id),
  ADD CONSTRAINT ck_invoice_line_price_override_pair
  CHECK(
    (price_override_reason IS NULL AND price_overridden_by IS NULL)
    OR (price_override_reason IS NOT NULL AND length(btrim(price_override_reason))>=5 AND price_overridden_by IS NOT NULL)
  );
