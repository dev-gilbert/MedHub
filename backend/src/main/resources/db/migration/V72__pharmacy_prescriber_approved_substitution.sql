-- Phase 3 pharmacy: per-prescription therapeutic substitution requires explicit approval by the original prescriber.
CREATE TABLE public.pharmacy_substitution_requests (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  patient_id UUID NOT NULL,
  prescription_id UUID NOT NULL,
  original_medication_id UUID NOT NULL,
  substitute_medication_id UUID NOT NULL,
  requested_by UUID NOT NULL REFERENCES public.app_users(id),
  reason TEXT NOT NULL CHECK(length(trim(reason))>0),
  status TEXT NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','APPROVED','REJECTED','DISPENSED')),
  requested_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  decided_by UUID REFERENCES public.app_users(id),
  decided_at TIMESTAMPTZ,
  decision_note TEXT,
  dispensed_by UUID REFERENCES public.app_users(id),
  dispensed_at TIMESTAMPTZ,
  idempotency_key TEXT NOT NULL CHECK(length(trim(idempotency_key))>0),
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,idempotency_key),
  FOREIGN KEY(tenant_id,facility_id,patient_id)
    REFERENCES public.patient_records(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,prescription_id)
    REFERENCES public.pharmacy_prescriptions(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,original_medication_id)
    REFERENCES public.pharmacy_medications(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,substitute_medication_id)
    REFERENCES public.pharmacy_medications(tenant_id,facility_id,id),
  CHECK(original_medication_id<>substitute_medication_id),
  CHECK(
    (status='PENDING' AND decided_by IS NULL AND decided_at IS NULL AND decision_note IS NULL
      AND dispensed_by IS NULL AND dispensed_at IS NULL)
    OR
    (status IN ('APPROVED','REJECTED') AND decided_by IS NOT NULL AND decided_at IS NOT NULL
      AND decision_note IS NOT NULL AND length(trim(decision_note))>0
      AND dispensed_by IS NULL AND dispensed_at IS NULL)
    OR
    (status='DISPENSED' AND decided_by IS NOT NULL AND decided_at IS NOT NULL
      AND decision_note IS NOT NULL AND length(trim(decision_note))>0
      AND dispensed_by IS NOT NULL AND dispensed_at IS NOT NULL)
  )
);

ALTER TABLE public.pharmacy_substitution_requests ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.pharmacy_substitution_requests FORCE ROW LEVEL SECURITY;
CREATE POLICY pharmacy_substitution_tenant_isolation
  ON public.pharmacy_substitution_requests
  USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
  WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE UNIQUE INDEX pharmacy_one_active_substitution_per_prescription
  ON public.pharmacy_substitution_requests(tenant_id,facility_id,prescription_id)
  WHERE status IN ('PENDING','APPROVED','DISPENSED');
CREATE INDEX pharmacy_substitution_review_queue
  ON public.pharmacy_substitution_requests(tenant_id,facility_id,status,requested_at);

CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_substitution_request()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE patient uuid; original_med uuid; prescriber uuid; prescription_status text;
        dispensed numeric(12,3); substitute_active boolean;
BEGIN
  IF TG_OP='DELETE' THEN
    RAISE EXCEPTION 'Substitution authorization history is retained' USING ERRCODE='42501';
  END IF;

  SELECT patient_id,medication_id,prescribed_by,status,dispensed_quantity
    INTO patient,original_med,prescriber,prescription_status,dispensed
  FROM public.pharmacy_prescriptions
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.prescription_id
  FOR UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Prescription not found for substitution' USING ERRCODE='23503';
  END IF;

  IF NOT EXISTS(
    SELECT 1 FROM public.patient_facility_access a
    JOIN public.patient_records p ON p.tenant_id=a.tenant_id AND p.id=a.patient_id
    WHERE a.tenant_id=NEW.tenant_id AND a.facility_id=NEW.facility_id
      AND a.patient_id=NEW.patient_id AND a.access_status='ACTIVE' AND p.record_status='ACTIVE'
  ) THEN
    RAISE EXCEPTION 'Active patient facility access is required for substitution' USING ERRCODE='23514';
  END IF;

  IF TG_OP='INSERT' THEN
    SELECT active INTO substitute_active
    FROM public.pharmacy_medications
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.substitute_medication_id
    FOR UPDATE;
    IF NEW.patient_id<>patient OR NEW.original_medication_id<>original_med
       OR NEW.substitute_medication_id=original_med OR substitute_active IS DISTINCT FROM TRUE
       OR prescription_status NOT IN ('APPROVED','PARTIALLY_DISPENSED')
       OR dispensed<>0 OR NEW.requested_by=prescriber THEN
      RAISE EXCEPTION 'Substitution request requires an active alternative and an unfilled authorized prescription' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;

  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.patient_id,NEW.prescription_id,NEW.original_medication_id,
         NEW.substitute_medication_id,NEW.requested_by,NEW.reason,NEW.requested_at,NEW.idempotency_key)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.patient_id,OLD.prescription_id,OLD.original_medication_id,
         OLD.substitute_medication_id,OLD.requested_by,OLD.reason,OLD.requested_at,OLD.idempotency_key) THEN
    RAISE EXCEPTION 'Substitution request content is immutable' USING ERRCODE='42501';
  END IF;

  IF OLD.status='PENDING' AND NEW.status IN ('APPROVED','REJECTED') THEN
    IF NEW.decided_by<>prescriber OR NEW.decided_by=NEW.requested_by OR NEW.decided_at IS NULL
       OR NEW.decision_note IS NULL OR length(trim(NEW.decision_note))=0
       OR NEW.dispensed_by IS NOT NULL OR NEW.dispensed_at IS NOT NULL
       OR (NEW.status='APPROVED' AND (dispensed<>0 OR NOT EXISTS(
         SELECT 1 FROM public.pharmacy_medications sm
         WHERE sm.tenant_id=NEW.tenant_id AND sm.facility_id=NEW.facility_id
           AND sm.id=NEW.substitute_medication_id AND sm.active=TRUE
       ))) THEN
      RAISE EXCEPTION 'Only the original prescriber may approve or reject a substitution' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;

  IF OLD.status='APPROVED' AND NEW.status='DISPENSED' THEN
    IF NEW.decided_by IS DISTINCT FROM OLD.decided_by OR NEW.decided_at IS DISTINCT FROM OLD.decided_at
       OR NEW.decision_note IS DISTINCT FROM OLD.decision_note
       OR NEW.dispensed_by IS NULL OR NEW.dispensed_by=prescriber OR NEW.dispensed_at IS NULL
       OR NOT EXISTS(
         SELECT 1 FROM public.pharmacy_movements m
         JOIN public.pharmacy_lots l ON l.tenant_id=m.tenant_id AND l.facility_id=m.facility_id AND l.id=m.lot_id
         WHERE m.tenant_id=NEW.tenant_id AND m.facility_id=NEW.facility_id
           AND m.prescription_id=NEW.prescription_id AND m.kind='DISPENSE' AND m.created_by=NEW.dispensed_by
           AND l.medication_id=NEW.substitute_medication_id
       ) THEN
      RAISE EXCEPTION 'Substitution can be completed only after dispensing the approved alternative' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'Invalid substitution authorization transition' USING ERRCODE='23514';
END $$;

CREATE TRIGGER pharmacy_substitution_request_guard
  BEFORE INSERT OR UPDATE OR DELETE ON public.pharmacy_substitution_requests
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_substitution_request();

-- A dispense may use the prescribed medicine or a substitute explicitly approved by the original prescriber.
CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_movement()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  lot_medication uuid;
  lot_medication_active boolean;
  lot_expiry date;
  available numeric(12,3);
  lot_unit_cost numeric(14,2);
  lot_cost_currency char(3);
  next_unit_cost numeric(14,2);
  next_cost_currency char(3);
  prescription_patient uuid;
  prescription_medication uuid;
  prescription_quantity numeric(12,3);
  prescription_dispensed_quantity numeric(12,3);
  prescription_status text;
  delta numeric(12,3);
  approved_substitute uuid;
  prescription_found boolean;
BEGIN
  SELECT l.medication_id,l.expiry_date,l.on_hand_quantity,l.unit_cost,l.cost_currency,m.active
    INTO lot_medication,lot_expiry,available,lot_unit_cost,lot_cost_currency,lot_medication_active
  FROM public.pharmacy_lots l
  JOIN public.pharmacy_medications m ON m.tenant_id=l.tenant_id AND m.facility_id=l.facility_id AND m.id=l.medication_id
  WHERE l.tenant_id=NEW.tenant_id AND l.facility_id=NEW.facility_id AND l.id=NEW.lot_id
  FOR UPDATE OF l,m;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Pharmacy lot not found' USING ERRCODE='23503';
  END IF;

  delta:=CASE WHEN NEW.kind IN ('RECEIPT','ADJUST_IN') THEN NEW.quantity ELSE -NEW.quantity END;
  IF delta<0 AND available<NEW.quantity THEN
    RAISE EXCEPTION 'Insufficient pharmacy stock' USING ERRCODE='23514';
  END IF;
  IF delta<0 AND (NEW.unit_cost IS DISTINCT FROM lot_unit_cost OR NEW.cost_currency<>lot_cost_currency) THEN
    RAISE EXCEPTION 'Stock outflow must use the current immutable lot cost basis' USING ERRCODE='23514';
  END IF;

  IF NEW.kind='DISPENSE' THEN
    IF lot_medication_active IS DISTINCT FROM TRUE THEN
      RAISE EXCEPTION 'Inactive medication cannot be dispensed' USING ERRCODE='23514';
    END IF;
    IF lot_expiry<current_date THEN
      RAISE EXCEPTION 'Expired medication lot cannot be dispensed' USING ERRCODE='23514';
    END IF;
    SELECT patient_id,medication_id,quantity,status,dispensed_quantity
      INTO prescription_patient,prescription_medication,prescription_quantity,prescription_status,prescription_dispensed_quantity
    FROM public.pharmacy_prescriptions
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.prescription_id
    FOR UPDATE;
    prescription_found:=FOUND;
    SELECT substitute_medication_id INTO approved_substitute
    FROM public.pharmacy_substitution_requests
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id
      AND prescription_id=NEW.prescription_id AND status IN ('APPROVED','DISPENSED')
    ORDER BY requested_at DESC LIMIT 1;
    IF NOT prescription_found OR prescription_status NOT IN ('APPROVED','PARTIALLY_DISPENSED')
       OR (approved_substitute IS NOT NULL AND approved_substitute<>lot_medication)
       OR (approved_substitute IS NULL AND prescription_medication<>lot_medication)
       OR prescription_quantity-prescription_dispensed_quantity<NEW.quantity
       OR NOT EXISTS(
         SELECT 1 FROM public.patient_facility_access a
         JOIN public.patient_records p ON p.tenant_id=a.tenant_id AND p.id=a.patient_id
         WHERE a.tenant_id=NEW.tenant_id AND a.facility_id=NEW.facility_id
           AND a.patient_id=prescription_patient AND a.access_status='ACTIVE' AND p.record_status='ACTIVE'
       ) THEN
      RAISE EXCEPTION 'Dispense must match an approved prescription or prescriber-approved substitution and outstanding quantity' USING ERRCODE='23514';
    END IF;
  END IF;

  next_cost_currency:=lot_cost_currency;
  IF delta>0 THEN
    IF available=0 THEN
      next_unit_cost:=NEW.unit_cost;
      next_cost_currency:=NEW.cost_currency;
    ELSIF lot_unit_cost IS NULL OR NEW.unit_cost IS NULL
       OR lot_cost_currency<>NEW.cost_currency THEN
      next_unit_cost:=NULL;
    ELSE
      next_unit_cost:=round(((available*lot_unit_cost)+(NEW.quantity*NEW.unit_cost))/(available+NEW.quantity),2);
    END IF;
  ELSE
    next_unit_cost:=lot_unit_cost;
  END IF;

  UPDATE public.pharmacy_lots
    SET on_hand_quantity=on_hand_quantity+delta,
        unit_cost=next_unit_cost,
        cost_currency=next_cost_currency
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.lot_id;
  RETURN NEW;
END $$;

INSERT INTO public.permission_catalog(permission_key,description)
VALUES
 ('pharmacy.substitute.request','Request a medication substitution for prescriber review'),
 ('pharmacy.substitute.approve','Approve or reject a medication substitution as the original prescriber')
ON CONFLICT DO NOTHING;

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'pharmacy.substitute.request'
FROM public.tenant_roles WHERE role_key='PHARMACIST'
ON CONFLICT DO NOTHING;
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'pharmacy.substitute.approve'
FROM public.tenant_roles WHERE role_key='CLINICIAN'
ON CONFLICT DO NOTHING;
