-- Phase 2.2: enforce outpatient lifecycle invariants and establish receipts.
-- The database is the final guard against invalid transitions and concurrent
-- bookings. Application use cases still perform permission and workflow checks.

INSERT INTO permission_catalog(permission_key,description) VALUES
 ('patient.access.manage','Grant and revoke facility access to a tenant patient identity'),
 ('triage.escalate','Escalate triage observations and hand off responsibility'),
 ('encounter.amend','Create signed clinical note amendments'),
 ('invoice.reconcile','Review payment and invoice reconciliation'),
 ('schedule.manage','Configure provider and resource schedules')
ON CONFLICT(permission_key) DO NOTHING;

ALTER TABLE payments ADD CONSTRAINT uq_payments_tenant_facility_id UNIQUE(tenant_id,facility_id,id);

CREATE TABLE payment_receipts (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    payment_id UUID NOT NULL,
    receipt_number VARCHAR(80) NOT NULL,
    issued_by UUID NOT NULL REFERENCES app_users(id),
    issued_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    receipt_snapshot JSONB NOT NULL,
    PRIMARY KEY(tenant_id,id),
    FOREIGN KEY(tenant_id,facility_id) REFERENCES facilities(tenant_id,id),
    FOREIGN KEY(tenant_id,facility_id,payment_id) REFERENCES payments(tenant_id,facility_id,id),
    UNIQUE(tenant_id,facility_id,receipt_number),
    UNIQUE(tenant_id,payment_id)
);
ALTER TABLE payment_receipts ENABLE ROW LEVEL SECURITY;
ALTER TABLE payment_receipts FORCE ROW LEVEL SECURITY;
CREATE POLICY payment_receipts_tenant_isolation ON payment_receipts
 USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
 WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE FUNCTION medhub_reject_receipt_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'Issued payment receipts are immutable';
END $$;
CREATE TRIGGER trg_payment_receipts_immutable
BEFORE UPDATE OR DELETE ON payment_receipts
FOR EACH ROW EXECUTE FUNCTION medhub_reject_receipt_mutation();

CREATE FUNCTION medhub_validate_outpatient_transition() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE allowed BOOLEAN := FALSE;
BEGIN
  IF TG_TABLE_NAME='appointments' THEN
    IF OLD.status=NEW.status THEN RETURN NEW; END IF;
    allowed := CASE OLD.status
      WHEN 'BOOKED' THEN NEW.status IN ('CONFIRMED','CHECKED_IN','CANCELLED','NO_SHOW')
      WHEN 'CONFIRMED' THEN NEW.status IN ('CHECKED_IN','CANCELLED','NO_SHOW')
      WHEN 'CHECKED_IN' THEN NEW.status IN ('IN_SERVICE','CANCELLED')
      WHEN 'IN_SERVICE' THEN NEW.status IN ('COMPLETED','CANCELLED')
      ELSE FALSE END;
  ELSIF TG_TABLE_NAME='queue_tickets' THEN
    IF OLD.status=NEW.status THEN RETURN NEW; END IF;
    allowed := CASE OLD.status
      WHEN 'WAITING' THEN NEW.status IN ('CALLED','CANCELLED','LEFT')
      WHEN 'CALLED' THEN NEW.status IN ('WAITING','IN_SERVICE','CANCELLED','LEFT')
      WHEN 'IN_SERVICE' THEN NEW.status IN ('COMPLETED','CANCELLED')
      ELSE FALSE END;
  ELSIF TG_TABLE_NAME='encounters' THEN
    IF OLD.status=NEW.status THEN RETURN NEW; END IF;
    allowed := CASE OLD.status
      WHEN 'OPEN' THEN NEW.status IN ('IN_PROGRESS','CANCELLED')
      WHEN 'IN_PROGRESS' THEN NEW.status IN ('COMPLETED','CANCELLED')
      ELSE FALSE END;
  ELSIF TG_TABLE_NAME='clinical_orders' THEN
    IF OLD.status=NEW.status THEN RETURN NEW; END IF;
    allowed := CASE OLD.status
      WHEN 'REQUESTED' THEN NEW.status IN ('AUTHORIZED','REJECTED','CANCELLED')
      WHEN 'AUTHORIZED' THEN NEW.status IN ('SCHEDULED','IN_PROGRESS','CANCELLED')
      WHEN 'SCHEDULED' THEN NEW.status IN ('IN_PROGRESS','CANCELLED')
      WHEN 'IN_PROGRESS' THEN NEW.status IN ('COMPLETED','CANCELLED')
      ELSE FALSE END;
  ELSIF TG_TABLE_NAME='invoices' THEN
    IF OLD.status=NEW.status THEN RETURN NEW; END IF;
    allowed := CASE OLD.status
      WHEN 'DRAFT' THEN NEW.status IN ('ISSUED','VOID')
      WHEN 'ISSUED' THEN NEW.status IN ('PARTIALLY_PAID','PAID','VOID')
      WHEN 'PARTIALLY_PAID' THEN NEW.status IN ('PAID','ISSUED','VOID')
      WHEN 'PAID' THEN NEW.status IN ('PARTIALLY_PAID','ISSUED')
      ELSE FALSE END;
  ELSIF TG_TABLE_NAME='follow_up_tasks' THEN
    IF OLD.status=NEW.status THEN RETURN NEW; END IF;
    allowed := CASE OLD.status
      WHEN 'OPEN' THEN NEW.status IN ('COMPLETED','CANCELLED','OVERDUE')
      WHEN 'OVERDUE' THEN NEW.status IN ('COMPLETED','CANCELLED')
      ELSE FALSE END;
  END IF;
  IF NOT allowed THEN
    RAISE EXCEPTION 'Invalid % transition: % -> %',TG_TABLE_NAME,OLD.status,NEW.status
      USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_appointment_state BEFORE UPDATE OF status ON appointments
FOR EACH ROW EXECUTE FUNCTION medhub_validate_outpatient_transition();
CREATE TRIGGER trg_queue_state BEFORE UPDATE OF status ON queue_tickets
FOR EACH ROW EXECUTE FUNCTION medhub_validate_outpatient_transition();
CREATE TRIGGER trg_encounter_state BEFORE UPDATE OF status ON encounters
FOR EACH ROW EXECUTE FUNCTION medhub_validate_outpatient_transition();
CREATE TRIGGER trg_order_state BEFORE UPDATE OF status ON clinical_orders
FOR EACH ROW EXECUTE FUNCTION medhub_validate_outpatient_transition();
CREATE TRIGGER trg_invoice_state BEFORE UPDATE OF status ON invoices
FOR EACH ROW EXECUTE FUNCTION medhub_validate_outpatient_transition();
CREATE TRIGGER trg_follow_up_state BEFORE UPDATE OF status ON follow_up_tasks
FOR EACH ROW EXECUTE FUNCTION medhub_validate_outpatient_transition();

-- Serialize resource bookings before checking overlapping intervals. A slot is
-- unique for an active provider/resource/service-point, not merely a UI check.
CREATE FUNCTION medhub_prevent_appointment_overlap() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE resource_key TEXT;
BEGIN
  IF NEW.status NOT IN ('BOOKED','CONFIRMED','CHECKED_IN','IN_SERVICE') THEN
    RETURN NEW;
  END IF;
  SELECT COALESCE(
      CASE WHEN NEW.provider_user_id IS NOT NULL THEN 'PROVIDER:'||NEW.provider_user_id::text END,
      CASE WHEN ps.resource_key IS NOT NULL THEN 'RESOURCE:'||ps.resource_key END,
      CASE WHEN NEW.service_point_id IS NOT NULL THEN 'SERVICE_POINT:'||NEW.service_point_id::text END,
      'SCHEDULE:'||COALESCE(NEW.schedule_id::text,NEW.department_id::text))
    INTO resource_key
    FROM (SELECT 1) seed
    LEFT JOIN provider_schedules ps
      ON ps.tenant_id=NEW.tenant_id AND ps.facility_id=NEW.facility_id AND ps.id=NEW.schedule_id;
  PERFORM pg_advisory_xact_lock(hashtextextended(
      NEW.tenant_id::text||':'||NEW.facility_id::text||':'||resource_key,0));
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
       AND COALESCE(
         CASE WHEN a.provider_user_id IS NOT NULL THEN 'PROVIDER:'||a.provider_user_id::text END,
         CASE WHEN existing_schedule.resource_key IS NOT NULL THEN 'RESOURCE:'||existing_schedule.resource_key END,
         CASE WHEN a.service_point_id IS NOT NULL THEN 'SERVICE_POINT:'||a.service_point_id::text END,
         'SCHEDULE:'||COALESCE(a.schedule_id::text,a.department_id::text))=resource_key
  ) THEN
    RAISE EXCEPTION 'Appointment resource is already booked for this time'
      USING ERRCODE='23P01';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_appointment_no_overlap
BEFORE INSERT OR UPDATE OF starts_at,ends_at,status,provider_user_id,service_point_id,schedule_id
ON appointments FOR EACH ROW EXECUTE FUNCTION medhub_prevent_appointment_overlap();

CREATE UNIQUE INDEX uq_active_appointment_queue
 ON queue_tickets(tenant_id,facility_id,appointment_id)
 WHERE appointment_id IS NOT NULL AND status IN ('WAITING','CALLED','IN_SERVICE');

-- Operational role templates. Clinical authority is assigned to clinical roles,
-- never inherited by an organization owner or facility administrator.

-- Existing organization-owner/facility-admin templates receive configuration
-- permissions only. Clinical authority remains assigned to clinical templates.
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT r.tenant_id,r.id,p.permission_key
  FROM public.tenant_roles r
 CROSS JOIN unnest(ARRAY['catalog.read','catalog.manage','billing.policy.manage','schedule.manage','report.read']::TEXT[]) p(permission_key)
 WHERE r.role_key IN ('ORGANIZATION_OWNER','FACILITY_ADMIN')
ON CONFLICT DO NOTHING;

CREATE FUNCTION medhub_seed_outpatient_role_permissions() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.role_key='ORGANIZATION_OWNER' OR NEW.role_key='FACILITY_ADMIN' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key FROM unnest(ARRAY[
      'catalog.read','catalog.manage','billing.policy.manage','schedule.manage','report.read'
    ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
    IF NEW.role_key='ORGANIZATION_OWNER' THEN
      INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
      VALUES
       (NEW.tenant_id,'RECEPTIONIST','Receptionist','Patient registration, appointments and reception queues.','FACILITY',TRUE,TRUE),
       (NEW.tenant_id,'TRIAGE_NURSE','Triage Nurse','Records observations and clinical escalation handoffs.','FACILITY',TRUE,TRUE),
       (NEW.tenant_id,'CLINICIAN','Clinician','Manages encounters, clinical notes, diagnoses and service orders.','FACILITY',TRUE,TRUE),
       (NEW.tenant_id,'CASHIER','Cashier','Issues invoices and records or reverses manual payments.','FACILITY',TRUE,TRUE),
       (NEW.tenant_id,'BILLING_OFFICER','Billing Officer','Manages billing policy and reconciles payments.','FACILITY',TRUE,TRUE)
      ON CONFLICT(tenant_id,role_key) DO NOTHING;
    END IF;
  ELSIF NEW.role_key='RECEPTIONIST' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key FROM unnest(ARRAY[
      'patient.read','patient.register','appointment.read','appointment.manage',
      'queue.manage','catalog.read','billing.read','followup.manage'
    ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='TRIAGE_NURSE' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key FROM unnest(ARRAY[
      'patient.read','appointment.read','queue.manage','triage.record','triage.escalate',
      'encounter.read'
    ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='CLINICIAN' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key FROM unnest(ARRAY[
      'patient.read','appointment.read','encounter.read','encounter.create',
      'encounter.document','encounter.sign','encounter.amend','order.read',
      'order.create','order.cancel','catalog.read','billing.read','followup.manage'
    ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='CASHIER' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key FROM unnest(ARRAY[
      'patient.read','billing.read','billing.manage','payment.collect','payment.reverse'
    ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='BILLING_OFFICER' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key FROM unnest(ARRAY[
      'billing.read','billing.manage','billing.policy.manage','payment.collect',
      'payment.reverse','invoice.reconcile','report.read'
    ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_seed_outpatient_role_permissions
AFTER INSERT ON public.tenant_roles
FOR EACH ROW EXECUTE FUNCTION medhub_seed_outpatient_role_permissions();

-- Seed existing organizations by replaying their organization-owner template
-- insertion trigger once; no clinical permissions are granted to administrators.
INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
SELECT tenant_id,'RECEPTIONIST','Receptionist','Patient registration, appointments and reception queues.','FACILITY',TRUE,TRUE
FROM public.tenant_roles WHERE role_key='ORGANIZATION_OWNER'
ON CONFLICT(tenant_id,role_key) DO NOTHING;
INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
SELECT tenant_id,'TRIAGE_NURSE','Triage Nurse','Records observations and clinical escalation handoffs.','FACILITY',TRUE,TRUE
FROM public.tenant_roles WHERE role_key='ORGANIZATION_OWNER'
ON CONFLICT(tenant_id,role_key) DO NOTHING;
INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
SELECT tenant_id,'CLINICIAN','Clinician','Manages encounters, clinical notes, diagnoses and service orders.','FACILITY',TRUE,TRUE
FROM public.tenant_roles WHERE role_key='ORGANIZATION_OWNER'
ON CONFLICT(tenant_id,role_key) DO NOTHING;
INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
SELECT tenant_id,'CASHIER','Cashier','Issues invoices and records or reverses manual payments.','FACILITY',TRUE,TRUE
FROM public.tenant_roles WHERE role_key='ORGANIZATION_OWNER'
ON CONFLICT(tenant_id,role_key) DO NOTHING;
INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
SELECT tenant_id,'BILLING_OFFICER','Billing Officer','Manages billing policy and reconciles payments.','FACILITY',TRUE,TRUE
FROM public.tenant_roles WHERE role_key='ORGANIZATION_OWNER'
ON CONFLICT(tenant_id,role_key) DO NOTHING;
