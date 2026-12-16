-- Invoice voiding is reasoned, attributable and only allowed before any
-- collection. Issued invoice history is retained; no invoice is deleted.

ALTER TABLE public.invoices
  ADD COLUMN voided_by UUID REFERENCES public.app_users(id),
  ADD COLUMN voided_at TIMESTAMPTZ,
  ADD COLUMN void_reason VARCHAR(2000);

UPDATE public.invoices
   SET voided_by=created_by,voided_at=coalesce(updated_at,created_at),
       void_reason='LEGACY_VOID_REASON_NOT_RECORDED'
 WHERE status='VOID';

DO $migration$
DECLARE item RECORD;
BEGIN
  FOR item IN
    SELECT conname FROM pg_constraint
     WHERE conrelid='public.invoices'::regclass AND contype='c'
       AND pg_get_constraintdef(oid) ILIKE '%issued_at%'
  LOOP
    EXECUTE format('ALTER TABLE public.invoices DROP CONSTRAINT %I',item.conname);
  END LOOP;
END
$migration$;

ALTER TABLE public.invoices
  ADD CONSTRAINT ck_invoice_issue_timestamp
  CHECK(
    (status='DRAFT' AND issued_at IS NULL)
    OR (status IN ('ISSUED','PARTIALLY_PAID','PAID','REFUNDED') AND issued_at IS NOT NULL)
    OR status='VOID'
  ),
  ADD CONSTRAINT ck_invoice_void_metadata
  CHECK(
    (status='VOID' AND voided_by IS NOT NULL AND voided_at IS NOT NULL
      AND void_reason IS NOT NULL AND length(btrim(void_reason))>=5)
    OR (status<>'VOID' AND voided_by IS NULL AND voided_at IS NULL AND void_reason IS NULL)
  );

CREATE FUNCTION public.medhub_guard_invoice_void() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.status='VOID' AND OLD.status<>'VOID' THEN
    IF OLD.status NOT IN ('DRAFT','ISSUED') OR OLD.amount_paid<>0 OR
       EXISTS(SELECT 1 FROM public.payments p
         WHERE p.tenant_id=OLD.tenant_id AND p.facility_id=OLD.facility_id AND p.invoice_id=OLD.id) THEN
      RAISE EXCEPTION 'Only unpaid draft or issued invoices can be voided';
    END IF;
    IF NEW.voided_by IS NULL OR NEW.voided_at IS NULL OR
       NEW.void_reason IS NULL OR length(btrim(NEW.void_reason))<5 THEN
      RAISE EXCEPTION 'Voiding an invoice requires an actor, timestamp and reason';
    END IF;
  ELSIF OLD.status='VOID' THEN
    RAISE EXCEPTION 'Voided invoices are immutable';
  ELSIF NEW.voided_by IS NOT NULL OR NEW.voided_at IS NOT NULL OR NEW.void_reason IS NOT NULL THEN
    RAISE EXCEPTION 'Void metadata is only valid on a voided invoice';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_guard_invoice_void
BEFORE UPDATE ON public.invoices
FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_invoice_void();
