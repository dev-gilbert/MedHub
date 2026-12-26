-- Phase 2.3: harden cross-resource integrity and financial ledger invariants.

ALTER TABLE queue_tickets ADD COLUMN cancellation_reason TEXT;
ALTER TABLE queue_tickets ADD CONSTRAINT ck_queue_terminal_reason
  CHECK (status NOT IN ('CANCELLED','LEFT') OR cancellation_reason IS NOT NULL);

CREATE UNIQUE INDEX uq_active_encounter_appointment
  ON encounters(tenant_id,facility_id,appointment_id)
  WHERE appointment_id IS NOT NULL AND status IN ('OPEN','IN_PROGRESS');

CREATE UNIQUE INDEX uq_invoice_order_once
  ON invoice_lines(tenant_id,order_id)
  WHERE order_id IS NOT NULL;

-- Serialize bookings per facility, then independently protect provider,
-- configured resource, service point and schedule overlap constraints.
CREATE OR REPLACE FUNCTION medhub_prevent_appointment_overlap() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE new_resource TEXT;
BEGIN
  IF NEW.status NOT IN ('BOOKED','CONFIRMED','CHECKED_IN','IN_SERVICE') THEN
    RETURN NEW;
  END IF;
  SELECT resource_key INTO new_resource
    FROM provider_schedules
   WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.schedule_id;
  PERFORM pg_advisory_xact_lock(hashtextextended(NEW.tenant_id::text||':'||NEW.facility_id::text,0));
  IF EXISTS(
    SELECT 1 FROM appointments a
      LEFT JOIN provider_schedules existing_schedule
        ON existing_schedule.tenant_id=a.tenant_id
       AND existing_schedule.facility_id=a.facility_id
       AND existing_schedule.id=a.schedule_id
     WHERE a.tenant_id=NEW.tenant_id AND a.facility_id=NEW.facility_id
       AND a.id IS DISTINCT FROM NEW.id
       AND a.status IN ('BOOKED','CONFIRMED','CHECKED_IN','IN_SERVICE')
       AND a.starts_at < NEW.ends_at AND a.ends_at > NEW.starts_at
       AND (
         (NEW.provider_user_id IS NOT NULL AND a.provider_user_id=NEW.provider_user_id)
         OR (new_resource IS NOT NULL AND existing_schedule.resource_key=new_resource)
         OR (NEW.service_point_id IS NOT NULL AND a.service_point_id=NEW.service_point_id)
         OR (NEW.schedule_id IS NOT NULL AND a.schedule_id=NEW.schedule_id)
       )
  ) THEN
    RAISE EXCEPTION 'Appointment provider or resource is already booked for this time'
      USING ERRCODE='23P01';
  END IF;
  RETURN NEW;
END $$;

-- Prevent cross-facility service references and protect issued invoice lines.
CREATE FUNCTION medhub_validate_outpatient_line_scope() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE invoice_facility UUID; service_facility UUID; order_facility UUID; invoice_status TEXT;
BEGIN
  SELECT facility_id,status INTO invoice_facility,invoice_status
    FROM invoices WHERE tenant_id=NEW.tenant_id AND id=NEW.invoice_id;
  IF invoice_facility IS NULL THEN
    RAISE EXCEPTION 'Invoice not found for invoice line' USING ERRCODE='23503';
  END IF;
  IF invoice_status<>'DRAFT' THEN
    RAISE EXCEPTION 'Issued invoice lines are immutable' USING ERRCODE='23514';
  END IF;
  IF NEW.service_id IS NOT NULL THEN
    SELECT facility_id INTO service_facility FROM service_catalog
     WHERE tenant_id=NEW.tenant_id AND id=NEW.service_id;
    IF service_facility IS DISTINCT FROM invoice_facility THEN
      RAISE EXCEPTION 'Invoice service must belong to the invoice facility' USING ERRCODE='23514';
    END IF;
  END IF;
  IF NEW.order_id IS NOT NULL THEN
    SELECT facility_id INTO order_facility FROM clinical_orders
     WHERE tenant_id=NEW.tenant_id AND id=NEW.order_id;
    IF order_facility IS DISTINCT FROM invoice_facility THEN
      RAISE EXCEPTION 'Invoice order must belong to the invoice facility' USING ERRCODE='23514';
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_invoice_line_scope
BEFORE INSERT OR UPDATE ON invoice_lines
FOR EACH ROW EXECUTE FUNCTION medhub_validate_outpatient_line_scope();

CREATE FUNCTION medhub_reject_issued_invoice_line_delete() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE invoice_status TEXT;
BEGIN
  SELECT status INTO invoice_status FROM invoices
   WHERE tenant_id=OLD.tenant_id AND id=OLD.invoice_id;
  IF invoice_status<>'DRAFT' THEN
    RAISE EXCEPTION 'Issued invoice lines are immutable' USING ERRCODE='23514';
  END IF;
  RETURN OLD;
END $$;
CREATE TRIGGER trg_invoice_line_delete_guard
BEFORE DELETE ON invoice_lines
FOR EACH ROW EXECUTE FUNCTION medhub_reject_issued_invoice_line_delete();

-- Issued invoice financial facts cannot be edited after issue. Payments may
-- still update amount_paid/status through the controlled payment workflow.
CREATE FUNCTION medhub_protect_issued_invoice() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status<>'DRAFT' AND (
    NEW.patient_id IS DISTINCT FROM OLD.patient_id OR
    NEW.encounter_id IS DISTINCT FROM OLD.encounter_id OR
    NEW.billing_policy IS DISTINCT FROM OLD.billing_policy OR
    NEW.currency IS DISTINCT FROM OLD.currency OR
    NEW.subtotal IS DISTINCT FROM OLD.subtotal OR
    NEW.tax_total IS DISTINCT FROM OLD.tax_total OR
    NEW.total IS DISTINCT FROM OLD.total
  ) THEN
    RAISE EXCEPTION 'Issued invoice financial facts are immutable' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_issued_invoice_immutable
BEFORE UPDATE ON invoices
FOR EACH ROW EXECUTE FUNCTION medhub_protect_issued_invoice();

-- Clinical order service references must be facility-local.
CREATE FUNCTION medhub_validate_order_service_scope() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE service_facility UUID;
BEGIN
  SELECT facility_id INTO service_facility FROM service_catalog
   WHERE tenant_id=NEW.tenant_id AND id=NEW.service_id;
  IF service_facility IS DISTINCT FROM NEW.facility_id THEN
    RAISE EXCEPTION 'Clinical order service must belong to the order facility' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_order_service_scope
BEFORE INSERT OR UPDATE OF service_id,facility_id ON clinical_orders
FOR EACH ROW EXECUTE FUNCTION medhub_validate_order_service_scope();

-- A triage observation cannot accidentally reference another patient's
-- appointment or queue ticket within the same facility.
CREATE FUNCTION medhub_validate_triage_patient_scope() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE linked_patient UUID;
BEGIN
  IF NEW.appointment_id IS NOT NULL THEN
    SELECT patient_id INTO linked_patient FROM appointments
     WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.appointment_id;
    IF linked_patient IS DISTINCT FROM NEW.patient_id THEN
      RAISE EXCEPTION 'Triage appointment belongs to another patient' USING ERRCODE='23514';
    END IF;
  END IF;
  IF NEW.queue_ticket_id IS NOT NULL THEN
    SELECT patient_id INTO linked_patient FROM queue_tickets
     WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.queue_ticket_id;
    IF linked_patient IS DISTINCT FROM NEW.patient_id THEN
      RAISE EXCEPTION 'Triage queue ticket belongs to another patient' USING ERRCODE='23514';
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_triage_patient_scope
BEFORE INSERT OR UPDATE OF patient_id,appointment_id,queue_ticket_id ON triage_observations
FOR EACH ROW EXECUTE FUNCTION medhub_validate_triage_patient_scope();

-- A posted payment is an immutable financial fact. Only a one-way reversal or
-- refund is allowed, with actor, timestamp and reason.
CREATE FUNCTION medhub_validate_payment_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE invoice_status TEXT; invoice_total NUMERIC(14,2); invoice_paid NUMERIC(14,2); invoice_currency CHAR(3);
BEGIN
  IF TG_OP='DELETE' THEN
    RAISE EXCEPTION 'Payment records cannot be deleted' USING ERRCODE='23514';
  END IF;
  IF TG_OP='INSERT' THEN
    SELECT status,total,amount_paid,currency INTO invoice_status,invoice_total,invoice_paid,invoice_currency
      FROM invoices WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.invoice_id
      FOR UPDATE;
    IF invoice_status NOT IN ('ISSUED','PARTIALLY_PAID') THEN
      RAISE EXCEPTION 'Payment requires an issued invoice with an outstanding balance' USING ERRCODE='23514';
    END IF;
    IF NEW.currency<>invoice_currency THEN
      RAISE EXCEPTION 'Payment currency must match invoice currency' USING ERRCODE='23514';
    END IF;
    IF NEW.amount > invoice_total-invoice_paid THEN
      RAISE EXCEPTION 'Payment exceeds invoice outstanding balance' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  IF NEW.tenant_id IS DISTINCT FROM OLD.tenant_id OR
     NEW.facility_id IS DISTINCT FROM OLD.facility_id OR
     NEW.invoice_id IS DISTINCT FROM OLD.invoice_id OR
     NEW.payment_number IS DISTINCT FROM OLD.payment_number OR
     NEW.method IS DISTINCT FROM OLD.method OR
     NEW.amount IS DISTINCT FROM OLD.amount OR
     NEW.currency IS DISTINCT FROM OLD.currency OR
     NEW.external_reference IS DISTINCT FROM OLD.external_reference OR
     NEW.idempotency_key IS DISTINCT FROM OLD.idempotency_key OR
     NEW.received_by IS DISTINCT FROM OLD.received_by OR
     NEW.received_at IS DISTINCT FROM OLD.received_at THEN
    RAISE EXCEPTION 'Posted payment facts are immutable' USING ERRCODE='23514';
  END IF;
  IF OLD.status<>'POSTED' OR NEW.status NOT IN ('REVERSED','REFUNDED') OR
     NEW.reversal_reason IS NULL OR NEW.reversed_by IS NULL OR NEW.reversed_at IS NULL THEN
    RAISE EXCEPTION 'Only a posted payment can be reversed or refunded with a reason' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_payment_ledger_guard
BEFORE INSERT OR UPDATE OR DELETE ON payments
FOR EACH ROW EXECUTE FUNCTION medhub_validate_payment_mutation();

-- Deferred check ensures invoice.amount_paid always reconciles to posted ledger
-- entries at transaction commit, including payment reversals.
CREATE FUNCTION medhub_assert_invoice_payment_balance() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE target_tenant UUID; target_invoice UUID; recorded NUMERIC(14,2); ledger NUMERIC(14,2);
BEGIN
  IF TG_OP='DELETE' THEN
    target_tenant:=OLD.tenant_id; target_invoice:=OLD.invoice_id;
  ELSE
    target_tenant:=NEW.tenant_id; target_invoice:=NEW.invoice_id;
  END IF;
  SELECT amount_paid INTO recorded FROM invoices
   WHERE tenant_id=target_tenant AND id=target_invoice;
  IF recorded IS NULL THEN RETURN NULL; END IF;
  SELECT coalesce(sum(amount),0) INTO ledger FROM payments
   WHERE tenant_id=target_tenant AND invoice_id=target_invoice AND status='POSTED';
  IF recorded<>ledger THEN
    RAISE EXCEPTION 'Invoice paid amount does not reconcile with posted payment ledger' USING ERRCODE='23514';
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER trg_invoice_payment_balance
AFTER INSERT OR UPDATE OR DELETE ON payments
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION medhub_assert_invoice_payment_balance();
