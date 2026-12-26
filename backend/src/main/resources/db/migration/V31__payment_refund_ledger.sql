-- Phase 2.8: partial/full refund ledger with immutable refund receipts.

CREATE TABLE payment_refunds (
  id UUID NOT NULL DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  invoice_id UUID NOT NULL,
  payment_id UUID NOT NULL,
  refund_number VARCHAR(80) NOT NULL,
  amount NUMERIC(14,2) NOT NULL CHECK(amount>0),
  currency CHAR(3) NOT NULL,
  reason TEXT NOT NULL CHECK(length(trim(reason))>=5),
  external_reference VARCHAR(160),
  idempotency_key VARCHAR(120) NOT NULL,
  refunded_by UUID NOT NULL REFERENCES app_users(id),
  refunded_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY(tenant_id,id),
  UNIQUE(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,invoice_id) REFERENCES invoices(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,payment_id) REFERENCES payments(tenant_id,facility_id,id),
  UNIQUE(tenant_id,idempotency_key),
  UNIQUE(tenant_id,facility_id,refund_number)
);
CREATE UNIQUE INDEX uq_payment_refund_external_reference
  ON payment_refunds(tenant_id,facility_id,external_reference)
  WHERE external_reference IS NOT NULL;
ALTER TABLE payment_refunds ENABLE ROW LEVEL SECURITY;
ALTER TABLE payment_refunds FORCE ROW LEVEL SECURITY;
CREATE POLICY payment_refunds_tenant_isolation ON payment_refunds
 USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
 WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE TABLE payment_refund_receipts (
  id UUID NOT NULL DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  refund_id UUID NOT NULL,
  receipt_number VARCHAR(80) NOT NULL,
  issued_by UUID NOT NULL REFERENCES app_users(id),
  issued_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  receipt_snapshot JSONB NOT NULL,
  PRIMARY KEY(tenant_id,id),
  FOREIGN KEY(tenant_id,facility_id,refund_id) REFERENCES payment_refunds(tenant_id,facility_id,id),
  UNIQUE(tenant_id,refund_id),
  UNIQUE(tenant_id,facility_id,receipt_number)
);
ALTER TABLE payment_refund_receipts ENABLE ROW LEVEL SECURITY;
ALTER TABLE payment_refund_receipts FORCE ROW LEVEL SECURITY;
CREATE POLICY payment_refund_receipts_tenant_isolation ON payment_refund_receipts
 USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
 WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE FUNCTION medhub_validate_refund_insert() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE payment_amount NUMERIC(14,2); payment_currency CHAR(3);
        payment_status TEXT; refunded NUMERIC(14,2);
        payment_invoice UUID;
BEGIN
  SELECT amount,currency,status,invoice_id INTO payment_amount,payment_currency,payment_status,payment_invoice
    FROM payments WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.payment_id
    FOR UPDATE;
  IF payment_status<>'POSTED' THEN
    RAISE EXCEPTION 'Only a posted payment can be refunded' USING ERRCODE='23514';
  END IF;
  IF payment_invoice IS DISTINCT FROM NEW.invoice_id OR payment_currency IS DISTINCT FROM NEW.currency THEN
    RAISE EXCEPTION 'Refund invoice and currency must match the original payment' USING ERRCODE='23514';
  END IF;
  SELECT coalesce(sum(amount),0) INTO refunded FROM payment_refunds
    WHERE tenant_id=NEW.tenant_id AND payment_id=NEW.payment_id;
  IF NEW.amount>payment_amount-refunded THEN
    RAISE EXCEPTION 'Refund exceeds the unrefunded payment balance' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_payment_refund_validate
BEFORE INSERT ON payment_refunds
FOR EACH ROW EXECUTE FUNCTION medhub_validate_refund_insert();

CREATE FUNCTION medhub_reject_refund_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'Posted refund records are immutable' USING ERRCODE='23514';
END $$;
CREATE TRIGGER trg_payment_refund_immutable
BEFORE UPDATE OR DELETE ON payment_refunds
FOR EACH ROW EXECUTE FUNCTION medhub_reject_refund_mutation();
CREATE TRIGGER trg_payment_refund_receipt_immutable
BEFORE UPDATE OR DELETE ON payment_refund_receipts
FOR EACH ROW EXECUTE FUNCTION medhub_reject_receipt_mutation();

CREATE FUNCTION medhub_assert_refund_has_receipt() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS(SELECT 1 FROM payment_refund_receipts r
    WHERE r.tenant_id=NEW.tenant_id AND r.facility_id=NEW.facility_id AND r.refund_id=NEW.id) THEN
    RAISE EXCEPTION 'Every posted refund must have an issued refund receipt' USING ERRCODE='23514';
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER trg_refund_requires_receipt
AFTER INSERT ON payment_refunds
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION medhub_assert_refund_has_receipt();

-- Net paid balance is posted collections minus posted refunds. Reversals remove
-- the original payment; refunds remain separate immutable ledger entries.
CREATE OR REPLACE FUNCTION medhub_assert_invoice_payment_balance() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE target_tenant UUID; target_invoice UUID; recorded NUMERIC(14,2);
        collections NUMERIC(14,2); refunds NUMERIC(14,2);
BEGIN
  target_tenant:=NEW.tenant_id; target_invoice:=NEW.invoice_id;
  SELECT amount_paid INTO recorded FROM invoices
   WHERE tenant_id=target_tenant AND id=target_invoice;
  IF recorded IS NULL THEN RETURN NULL; END IF;
  SELECT coalesce(sum(amount),0) INTO collections FROM payments
   WHERE tenant_id=target_tenant AND invoice_id=target_invoice AND status IN ('POSTED','REFUNDED');
  SELECT coalesce(sum(amount),0) INTO refunds FROM payment_refunds
   WHERE tenant_id=target_tenant AND invoice_id=target_invoice;
  IF recorded<>collections-refunds THEN
    RAISE EXCEPTION 'Invoice paid amount does not reconcile with collections less refunds' USING ERRCODE='23514';
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER trg_invoice_refund_balance
AFTER INSERT ON payment_refunds
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION medhub_assert_invoice_payment_balance();

CREATE OR REPLACE FUNCTION medhub_assert_invoice_paid_balance() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE collections NUMERIC(14,2); refunds NUMERIC(14,2); net_paid NUMERIC(14,2);
        current_paid NUMERIC(14,2); current_total NUMERIC(14,2); current_status TEXT;
BEGIN
  SELECT amount_paid,total,status INTO current_paid,current_total,current_status
    FROM invoices WHERE tenant_id=NEW.tenant_id AND id=NEW.id;
  IF current_paid IS NULL THEN RETURN NULL; END IF;
  SELECT coalesce(sum(amount),0) INTO collections FROM payments
   WHERE tenant_id=NEW.tenant_id AND invoice_id=NEW.id AND status IN ('POSTED','REFUNDED');
  SELECT coalesce(sum(amount),0) INTO refunds FROM payment_refunds
   WHERE tenant_id=NEW.tenant_id AND invoice_id=NEW.id;
  net_paid:=collections-refunds;
  IF current_paid<>net_paid THEN
    RAISE EXCEPTION 'Invoice amount_paid must equal posted collections less refunds' USING ERRCODE='23514';
  END IF;
  IF current_status='PAID' AND current_paid<>current_total THEN
    RAISE EXCEPTION 'A paid invoice must be settled in full' USING ERRCODE='23514';
  END IF;
  IF current_status='PARTIALLY_PAID' AND NOT (current_paid>0 AND current_paid<current_total) THEN
    RAISE EXCEPTION 'A partially paid invoice must have an outstanding balance' USING ERRCODE='23514';
  END IF;
  IF current_status='ISSUED' AND current_paid<>0 THEN
    RAISE EXCEPTION 'An unpaid issued invoice cannot contain posted payments' USING ERRCODE='23514';
  END IF;
  RETURN NULL;
END $$;

CREATE FUNCTION medhub_assert_payment_refund_balance() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE refunded NUMERIC(14,2); original_amount NUMERIC(14,2); payment_status TEXT;
BEGIN
  SELECT amount,status INTO original_amount,payment_status FROM payments
   WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.payment_id;
  SELECT coalesce(sum(amount),0) INTO refunded FROM payment_refunds
   WHERE tenant_id=NEW.tenant_id AND payment_id=NEW.payment_id;
  IF refunded>original_amount THEN
    RAISE EXCEPTION 'Refund ledger exceeds original payment' USING ERRCODE='23514';
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER trg_payment_refund_amount
AFTER INSERT ON payment_refunds
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION medhub_assert_payment_refund_balance();
