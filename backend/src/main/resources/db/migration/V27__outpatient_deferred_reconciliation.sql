-- Phase 2.4: deferred reconciliation and issued invoice integrity.

CREATE FUNCTION medhub_assert_payment_has_receipt() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS(
    SELECT 1 FROM payment_receipts r
     WHERE r.tenant_id=NEW.tenant_id AND r.facility_id=NEW.facility_id AND r.payment_id=NEW.id
  ) THEN
    RAISE EXCEPTION 'Every captured payment must have an issued receipt' USING ERRCODE='23514';
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER trg_payment_requires_receipt
AFTER INSERT ON payments
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION medhub_assert_payment_has_receipt();

CREATE OR REPLACE FUNCTION medhub_assert_invoice_paid_balance() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE ledger NUMERIC(14,2); current_paid NUMERIC(14,2);
        current_total NUMERIC(14,2); current_status TEXT;
BEGIN
  SELECT amount_paid,total,status INTO current_paid,current_total,current_status
    FROM invoices WHERE tenant_id=NEW.tenant_id AND id=NEW.id;
  IF current_paid IS NULL THEN RETURN NULL; END IF;
  SELECT coalesce(sum(amount),0) INTO ledger FROM payments
   WHERE tenant_id=NEW.tenant_id AND invoice_id=NEW.id AND status='POSTED';
  IF current_paid<>ledger THEN
    RAISE EXCEPTION 'Invoice amount_paid must equal the posted payment ledger' USING ERRCODE='23514';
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

CREATE OR REPLACE FUNCTION medhub_assert_invoice_totals() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE target_tenant UUID; target_invoice UUID; invoice_subtotal NUMERIC(14,2);
        invoice_tax NUMERIC(14,2); invoice_total NUMERIC(14,2); line_sum NUMERIC(14,2);
BEGIN
  IF TG_TABLE_NAME='invoices' THEN
    target_tenant:=NEW.tenant_id; target_invoice:=NEW.id;
  ELSIF TG_OP='DELETE' THEN
    target_tenant:=OLD.tenant_id; target_invoice:=OLD.invoice_id;
  ELSE
    target_tenant:=NEW.tenant_id; target_invoice:=NEW.invoice_id;
  END IF;
  SELECT subtotal,tax_total,total INTO invoice_subtotal,invoice_tax,invoice_total
    FROM invoices WHERE tenant_id=target_tenant AND id=target_invoice;
  IF invoice_subtotal IS NULL THEN RETURN NULL; END IF;
  SELECT coalesce(sum(line_total),0) INTO line_sum FROM invoice_lines
   WHERE tenant_id=target_tenant AND invoice_id=target_invoice;
  IF invoice_subtotal<>line_sum OR invoice_total<>invoice_subtotal+invoice_tax THEN
    RAISE EXCEPTION 'Invoice totals must reconcile with invoice lines and tax' USING ERRCODE='23514';
  END IF;
  RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER trg_invoice_header_totals
AFTER INSERT OR UPDATE ON invoices
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION medhub_assert_invoice_totals();
CREATE CONSTRAINT TRIGGER trg_invoice_line_totals
AFTER INSERT OR UPDATE OR DELETE ON invoice_lines
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION medhub_assert_invoice_totals();

-- Immutable issue metadata supplements the financial-field guard introduced
-- earlier; only status and payment balance fields can change after issue.
CREATE OR REPLACE FUNCTION medhub_protect_issued_invoice() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status<>'DRAFT' AND (
    NEW.invoice_number IS DISTINCT FROM OLD.invoice_number OR
    NEW.patient_id IS DISTINCT FROM OLD.patient_id OR
    NEW.encounter_id IS DISTINCT FROM OLD.encounter_id OR
    NEW.billing_policy IS DISTINCT FROM OLD.billing_policy OR
    NEW.currency IS DISTINCT FROM OLD.currency OR
    NEW.subtotal IS DISTINCT FROM OLD.subtotal OR
    NEW.tax_total IS DISTINCT FROM OLD.tax_total OR
    NEW.total IS DISTINCT FROM OLD.total OR
    NEW.issued_at IS DISTINCT FROM OLD.issued_at OR
    NEW.due_at IS DISTINCT FROM OLD.due_at OR
    NEW.created_by IS DISTINCT FROM OLD.created_by OR
    NEW.created_at IS DISTINCT FROM OLD.created_at
  ) THEN
    RAISE EXCEPTION 'Issued invoice facts are immutable' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
