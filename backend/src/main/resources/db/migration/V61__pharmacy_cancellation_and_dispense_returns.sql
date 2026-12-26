-- Phase 3: cancellation of unfilled prescriptions and auditable dispense returns.
ALTER TABLE public.pharmacy_prescriptions
  ADD COLUMN cancelled_by uuid REFERENCES public.app_users(id),
  ADD COLUMN cancelled_at timestamptz,
  ADD COLUMN cancellation_reason text;

ALTER TABLE public.pharmacy_prescriptions
  DROP CONSTRAINT IF EXISTS pharmacy_prescriptions_status_check,
  DROP CONSTRAINT IF EXISTS pharmacy_prescriptions_check1,
  DROP CONSTRAINT IF EXISTS pharmacy_prescription_dispensing_state_check;

ALTER TABLE public.pharmacy_prescriptions
  ADD CONSTRAINT pharmacy_prescriptions_status_check
    CHECK(status IN ('PENDING','APPROVED','REJECTED','PARTIALLY_DISPENSED','DISPENSED','CANCELLED')),
  ADD CONSTRAINT pharmacy_prescriptions_review_state_check
    CHECK(
      (status='PENDING' AND reviewed_by IS NULL AND reviewed_at IS NULL AND review_note IS NULL
        AND cancelled_by IS NULL AND cancelled_at IS NULL AND cancellation_reason IS NULL)
      OR (status IN ('APPROVED','REJECTED','PARTIALLY_DISPENSED','DISPENSED')
        AND reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL AND review_note IS NOT NULL
        AND cancelled_by IS NULL AND cancelled_at IS NULL AND cancellation_reason IS NULL)
      OR (status='CANCELLED' AND cancelled_by IS NOT NULL AND cancelled_at IS NOT NULL
        AND cancellation_reason IS NOT NULL AND length(trim(cancellation_reason))>0
        AND ((reviewed_by IS NULL AND reviewed_at IS NULL AND review_note IS NULL)
          OR (reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL AND review_note IS NOT NULL)))
    ),
  ADD CONSTRAINT pharmacy_prescription_dispensing_state_check
    CHECK(
      (status IN ('PENDING','APPROVED','REJECTED','CANCELLED') AND dispensed_quantity=0 AND dispensed_at IS NULL AND dispensed_by IS NULL)
      OR (status='PARTIALLY_DISPENSED' AND dispensed_quantity>0 AND dispensed_quantity<quantity AND dispensed_at IS NOT NULL AND dispensed_by IS NOT NULL)
      OR (status='DISPENSED' AND dispensed_quantity=quantity AND dispensed_at IS NOT NULL AND dispensed_by IS NOT NULL)
    );

CREATE TABLE public.pharmacy_dispense_returns (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  original_movement_id uuid NOT NULL,
  return_movement_id uuid NOT NULL,
  quantity numeric(12,3) NOT NULL CHECK(quantity>0),
  reason text NOT NULL CHECK(length(trim(reason))>0),
  idempotency_key text NOT NULL,
  returned_by uuid NOT NULL REFERENCES public.app_users(id),
  returned_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,idempotency_key),
  FOREIGN KEY(tenant_id,facility_id,original_movement_id)
    REFERENCES public.pharmacy_movements(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,return_movement_id)
    REFERENCES public.pharmacy_movements(tenant_id,facility_id,id)
);

ALTER TABLE public.pharmacy_dispense_returns ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.pharmacy_dispense_returns FORCE ROW LEVEL SECURITY;
CREATE POLICY pharmacy_dispense_returns_tenant_isolation ON public.pharmacy_dispense_returns
 USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
 WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE OR REPLACE FUNCTION public.medhub_protect_pharmacy_prescription()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE ledger_dispensed numeric(12,3);
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Prescriptions are retained as clinical records' USING ERRCODE='42501'; END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.patient_id,NEW.encounter_id,NEW.medication_id,
         NEW.quantity,NEW.instructions,NEW.prescribed_by,NEW.prescribed_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.patient_id,OLD.encounter_id,OLD.medication_id,
         OLD.quantity,OLD.instructions,OLD.prescribed_by,OLD.prescribed_at) THEN
    RAISE EXCEPTION 'Prescribed clinical content is immutable; create a new prescription' USING ERRCODE='42501';
  END IF;

  IF OLD.status IN ('PENDING','APPROVED') AND NEW.status='CANCELLED' THEN
    IF NEW.cancelled_by IS NULL OR NEW.cancelled_at IS NULL OR NEW.cancellation_reason IS NULL
       OR length(trim(NEW.cancellation_reason))=0
       OR ROW(NEW.reviewed_by,NEW.reviewed_at,NEW.review_note)
          IS DISTINCT FROM ROW(OLD.reviewed_by,OLD.reviewed_at,OLD.review_note)
       OR NEW.dispensed_quantity<>0 OR EXISTS(
         SELECT 1 FROM public.pharmacy_movements m
         WHERE m.tenant_id=OLD.tenant_id AND m.facility_id=OLD.facility_id
           AND m.prescription_id=OLD.id AND m.kind='DISPENSE'
       ) THEN
      RAISE EXCEPTION 'Only unfilled prescriptions may be cancelled with actor and reason' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;

  IF OLD.status='PENDING' AND NEW.status IN ('APPROVED','REJECTED') THEN
    IF NEW.reviewed_by IS NULL OR NEW.reviewed_at IS NULL OR NEW.reviewed_by=NEW.prescribed_by
       OR NEW.review_note IS NULL OR length(trim(NEW.review_note))=0
       OR NEW.dispensed_quantity<>0 OR NEW.dispensed_at IS NOT NULL OR NEW.dispensed_by IS NOT NULL THEN
      RAISE EXCEPTION 'Independent review provenance is required' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;

  IF OLD.status IN ('APPROVED','PARTIALLY_DISPENSED')
     AND NEW.status IN ('PARTIALLY_DISPENSED','DISPENSED') THEN
    IF ROW(NEW.reviewed_by,NEW.reviewed_at,NEW.review_note)
       IS DISTINCT FROM ROW(OLD.reviewed_by,OLD.reviewed_at,OLD.review_note)
       OR NEW.cancelled_by IS NOT NULL OR NEW.cancelled_at IS NOT NULL OR NEW.cancellation_reason IS NOT NULL THEN
      RAISE EXCEPTION 'Prescription review provenance is immutable' USING ERRCODE='23514';
    END IF;
    SELECT coalesce(sum(m.quantity),0) INTO ledger_dispensed
    FROM public.pharmacy_movements m
    WHERE m.tenant_id=OLD.tenant_id AND m.facility_id=OLD.facility_id
      AND m.prescription_id=OLD.id AND m.kind='DISPENSE';
    IF NEW.dispensed_quantity<>ledger_dispensed OR NEW.dispensed_by IS NULL OR NEW.dispensed_at IS NULL THEN
      RAISE EXCEPTION 'Dispensed quantity must match the immutable dispense ledger' USING ERRCODE='23514';
    END IF;
    IF NEW.status='PARTIALLY_DISPENSED' AND NOT (NEW.dispensed_quantity>0 AND NEW.dispensed_quantity<NEW.quantity) THEN
      RAISE EXCEPTION 'Partial dispensing must leave an outstanding quantity' USING ERRCODE='23514';
    END IF;
    IF NEW.status='DISPENSED' AND NEW.dispensed_quantity<>NEW.quantity THEN
      RAISE EXCEPTION 'Prescription cannot close before the full quantity is dispensed' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'Invalid prescription lifecycle transition' USING ERRCODE='23514';
END $$;

CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_dispense_return()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  original_kind text;
  original_lot uuid;
  original_quantity numeric(12,3);
  return_kind text;
  return_lot uuid;
  return_quantity numeric(12,3);
  returned_before numeric(12,3);
BEGIN
  SELECT kind,lot_id,quantity INTO original_kind,original_lot,original_quantity
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.original_movement_id
  FOR UPDATE;
  SELECT kind,lot_id,quantity INTO return_kind,return_lot,return_quantity
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.return_movement_id;
  SELECT coalesce(sum(quantity),0) INTO returned_before
  FROM public.pharmacy_dispense_returns
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND original_movement_id=NEW.original_movement_id;
  IF original_kind<>'DISPENSE' OR return_kind<>'ADJUST_IN'
     OR original_lot<>return_lot OR return_quantity<>NEW.quantity
     OR returned_before+NEW.quantity>original_quantity THEN
    RAISE EXCEPTION 'Return must match an unreturned quantity from the original dispense movement' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_pharmacy_dispense_return_provenance
BEFORE INSERT ON public.pharmacy_dispense_returns
FOR EACH ROW EXECUTE FUNCTION public.medhub_validate_pharmacy_dispense_return();

CREATE OR REPLACE FUNCTION public.medhub_reject_pharmacy_dispense_return_mutation()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Dispense return records are append-only' USING ERRCODE='42501'; END $$;
CREATE TRIGGER trg_pharmacy_dispense_return_immutable
BEFORE UPDATE OR DELETE ON public.pharmacy_dispense_returns
FOR EACH ROW EXECUTE FUNCTION public.medhub_reject_pharmacy_dispense_return_mutation();

INSERT INTO public.permission_catalog(permission_key,description)
VALUES('pharmacy.return','Record returns against previously dispensed quantities')
ON CONFLICT DO NOTHING;

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'pharmacy.return' FROM public.tenant_roles WHERE role_key='PHARMACY_STOCK'
ON CONFLICT DO NOTHING;
