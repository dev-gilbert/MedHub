-- Phase 3 pharmacy: append-only medication administration record (MAR).
-- Administration is recorded only against a posted dispense movement; no dose is inferred.
CREATE TABLE public.pharmacy_administration_events (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  patient_id UUID NOT NULL,
  prescription_id UUID NOT NULL,
  dispense_movement_id UUID NOT NULL,
  outcome TEXT NOT NULL CHECK(outcome IN ('ADMINISTERED','NOT_GIVEN','HELD')),
  administered_quantity NUMERIC(12,3) NOT NULL DEFAULT 0 CHECK(administered_quantity>=0),
  route_code VARCHAR(40),
  reason TEXT,
  administered_by UUID NOT NULL REFERENCES public.app_users(id),
  administered_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  idempotency_key TEXT NOT NULL CHECK(length(trim(idempotency_key))>0),
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,idempotency_key),
  FOREIGN KEY(tenant_id,facility_id,patient_id)
    REFERENCES public.patient_records(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,prescription_id)
    REFERENCES public.pharmacy_prescriptions(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,dispense_movement_id)
    REFERENCES public.pharmacy_movements(tenant_id,facility_id,id),
  CHECK(
    (outcome='ADMINISTERED' AND administered_quantity>0 AND route_code IS NOT NULL
      AND length(trim(route_code))>0)
    OR
    (outcome IN ('NOT_GIVEN','HELD') AND administered_quantity=0
      AND reason IS NOT NULL AND length(trim(reason))>0)
  )
);

ALTER TABLE public.pharmacy_administration_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.pharmacy_administration_events FORCE ROW LEVEL SECURITY;
CREATE POLICY pharmacy_administration_tenant_isolation
  ON public.pharmacy_administration_events
  USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
  WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE INDEX pharmacy_administration_patient_history
  ON public.pharmacy_administration_events(tenant_id,facility_id,patient_id,administered_at DESC);
CREATE INDEX pharmacy_administration_dispense_balance
  ON public.pharmacy_administration_events(tenant_id,facility_id,dispense_movement_id)
  WHERE outcome='ADMINISTERED';

CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_administration()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  lot_expiry date;
  movement_kind text;
  movement_prescription uuid;
  movement_quantity numeric(12,3);
  prescription_patient uuid;
  prescription_status text;
  prescription_route text;
  administered_before numeric(12,3);
  returned_before numeric(12,3);
BEGIN
  IF TG_OP<>'INSERT' THEN
    RAISE EXCEPTION 'Medication administration events are append-only' USING ERRCODE='42501';
  END IF;

  SELECT expiry_date INTO lot_expiry
  FROM public.pharmacy_lots
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id
    AND id=(SELECT lot_id FROM public.pharmacy_movements
      WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.dispense_movement_id)
  FOR UPDATE;

  SELECT kind,prescription_id,quantity INTO movement_kind,movement_prescription,movement_quantity
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.dispense_movement_id
  FOR UPDATE;

  SELECT patient_id,status,route_code INTO prescription_patient,prescription_status,prescription_route
  FROM public.pharmacy_prescriptions
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.prescription_id
  FOR UPDATE;

  IF movement_kind<>'DISPENSE' OR movement_prescription<>NEW.prescription_id
     OR prescription_patient<>NEW.patient_id
     OR prescription_status NOT IN ('PARTIALLY_DISPENSED','DISPENSED')
     OR NOT EXISTS(
       SELECT 1 FROM public.patient_facility_access a
       JOIN public.patient_records p ON p.tenant_id=a.tenant_id AND p.id=a.patient_id
       WHERE a.tenant_id=NEW.tenant_id AND a.facility_id=NEW.facility_id
         AND a.patient_id=NEW.patient_id AND a.access_status='ACTIVE'
         AND p.record_status='ACTIVE'
     ) THEN
    RAISE EXCEPTION 'Administration must reference an active patient''s posted dispense' USING ERRCODE='23514';
  END IF;

  IF NEW.outcome='ADMINISTERED' THEN
    IF lot_expiry<current_date OR NEW.route_code IS DISTINCT FROM prescription_route THEN
      RAISE EXCEPTION 'Administration route must match the prescription and the lot must be unexpired' USING ERRCODE='23514';
    END IF;
    SELECT coalesce(sum(administered_quantity),0) INTO administered_before
    FROM public.pharmacy_administration_events
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id
      AND dispense_movement_id=NEW.dispense_movement_id AND outcome='ADMINISTERED';
    SELECT coalesce(sum(quantity),0) INTO returned_before
    FROM public.pharmacy_dispense_returns
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id
      AND original_movement_id=NEW.dispense_movement_id;
    IF administered_before+returned_before+NEW.administered_quantity>movement_quantity THEN
      RAISE EXCEPTION 'Administration exceeds the unreturned dispensed quantity' USING ERRCODE='23514';
    END IF;
  ELSIF NEW.administered_quantity<>0 OR NEW.reason IS NULL OR length(trim(NEW.reason))=0 THEN
    RAISE EXCEPTION 'Not-given and held events require a reason and zero administered quantity' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER pharmacy_administration_guard
  BEFORE INSERT OR UPDATE OR DELETE ON public.pharmacy_administration_events
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_administration();

CREATE OR REPLACE FUNCTION public.medhub_guard_dispense_return_after_administration()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE original_quantity numeric(12,3); administered numeric(12,3); returned numeric(12,3);
BEGIN
  SELECT quantity INTO original_quantity
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id
    AND id=NEW.original_movement_id AND kind='DISPENSE'
  FOR UPDATE;
  IF original_quantity IS NULL THEN
    RAISE EXCEPTION 'Return requires an original dispense movement' USING ERRCODE='23514';
  END IF;
  SELECT coalesce(sum(administered_quantity),0) INTO administered
  FROM public.pharmacy_administration_events
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id
    AND dispense_movement_id=NEW.original_movement_id AND outcome='ADMINISTERED';
  SELECT coalesce(sum(quantity),0) INTO returned
  FROM public.pharmacy_dispense_returns
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id
    AND original_movement_id=NEW.original_movement_id;
  IF administered+returned+NEW.quantity>original_quantity THEN
    RAISE EXCEPTION 'Return exceeds the quantity not administered or previously returned' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER pharmacy_return_administration_guard
  BEFORE INSERT ON public.pharmacy_dispense_returns
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_dispense_return_after_administration();

INSERT INTO public.permission_catalog(permission_key,description)
VALUES('medication.administer','Record medication administration against an authorized dispense')
ON CONFLICT DO NOTHING;

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'medication.administer'
FROM public.tenant_roles WHERE role_key IN ('CLINICIAN','NURSE')
ON CONFLICT DO NOTHING;
