-- Phase 3: returned dispenses enter quarantine by default. Restocking requires an approved facility policy.
ALTER TABLE public.pharmacy_movements
  DROP CONSTRAINT IF EXISTS pharmacy_movements_kind_check,
  ADD CONSTRAINT pharmacy_movements_kind_check
    CHECK(kind IN ('RECEIPT','DISPENSE','ADJUST_IN','ADJUST_OUT','QUARANTINE_IN'));

ALTER TABLE public.pharmacy_dispense_returns
  ADD COLUMN condition text NOT NULL DEFAULT 'UNKNOWN'
    CHECK(condition IN ('SEALED_UNOPENED','OPENED','DAMAGED','TEMPERATURE_EXPOSED','UNKNOWN')),
  ADD COLUMN disposition text NOT NULL DEFAULT 'QUARANTINED'
    CHECK(disposition IN ('RESTOCKED','QUARANTINED')),
  ADD COLUMN storage_integrity_confirmed boolean NOT NULL DEFAULT false,
  ADD COLUMN restock_approved_by uuid REFERENCES public.app_users(id),
  ADD COLUMN restock_approved_at timestamptz,
  ADD COLUMN restock_approval_note text,
  ADD CONSTRAINT pharmacy_dispense_return_restock_attestation CHECK(
    (disposition='QUARANTINED' AND restock_approved_by IS NULL AND restock_approved_at IS NULL
      AND restock_approval_note IS NULL)
    OR (disposition='RESTOCKED' AND condition='SEALED_UNOPENED' AND storage_integrity_confirmed=true
      AND restock_approved_by IS NOT NULL AND restock_approved_at IS NOT NULL
      AND restock_approval_note IS NOT NULL AND length(trim(restock_approval_note))>0)
  );

CREATE TABLE public.pharmacy_return_policies (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  allow_restock_sealed_unopened boolean NOT NULL DEFAULT false,
  require_storage_integrity boolean NOT NULL DEFAULT true,
  status text NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','APPROVED','RETIRED')),
  created_by uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  approved_by uuid REFERENCES public.app_users(id),
  approved_at timestamptz,
  approval_note text,
  UNIQUE(tenant_id,facility_id,id),
  CHECK((status='DRAFT' AND approved_by IS NULL AND approved_at IS NULL AND approval_note IS NULL)
     OR (status IN ('APPROVED','RETIRED') AND approved_by IS NOT NULL AND approved_at IS NOT NULL
         AND approval_note IS NOT NULL AND length(trim(approval_note))>0))
);
CREATE UNIQUE INDEX pharmacy_one_approved_return_policy
  ON public.pharmacy_return_policies(tenant_id,facility_id) WHERE status='APPROVED';
ALTER TABLE public.pharmacy_return_policies ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.pharmacy_return_policies FORCE ROW LEVEL SECURITY;
CREATE POLICY pharmacy_return_policies_tenant_isolation ON public.pharmacy_return_policies
 USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
 WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE OR REPLACE FUNCTION public.medhub_guard_pharmacy_return_policy()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Pharmacy return policy history is retained' USING ERRCODE='42501'; END IF;
  IF TG_OP='INSERT' THEN
    IF NEW.status<>'DRAFT' THEN RAISE EXCEPTION 'New return policies must begin as drafts' USING ERRCODE='23514'; END IF;
    RETURN NEW;
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.allow_restock_sealed_unopened,
         NEW.require_storage_integrity,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.allow_restock_sealed_unopened,
         OLD.require_storage_integrity,OLD.created_by,OLD.created_at) THEN
    RAISE EXCEPTION 'Return policy terms are immutable after draft creation' USING ERRCODE='42501';
  END IF;
  IF OLD.status='DRAFT' AND NEW.status='APPROVED' AND NEW.approved_by IS NOT NULL
     AND NEW.approved_by<>OLD.created_by AND NEW.approved_at IS NOT NULL
     AND NEW.approval_note IS NOT NULL AND length(trim(NEW.approval_note))>0 THEN RETURN NEW; END IF;
  IF OLD.status='APPROVED' AND NEW.status='RETIRED'
     AND NEW.approved_by=OLD.approved_by AND NEW.approved_at=OLD.approved_at
     AND NEW.approval_note=OLD.approval_note THEN RETURN NEW; END IF;
  RAISE EXCEPTION 'Invalid pharmacy return policy transition' USING ERRCODE='23514';
END $$;
CREATE TRIGGER pharmacy_return_policy_guard BEFORE INSERT OR UPDATE OR DELETE ON public.pharmacy_return_policies
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_pharmacy_return_policy();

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

  delta:=CASE
    WHEN NEW.kind IN ('RECEIPT','ADJUST_IN') THEN NEW.quantity
    WHEN NEW.kind='QUARANTINE_IN' THEN 0
    ELSE -NEW.quantity END;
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
ON CONFLICT DO NOTHING;CREATE OR REPLACE FUNCTION public.medhub_require_quarantine_return_record()
RETURNS trigger LANGUAGE plpgsql AS $
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM public.pharmacy_dispense_returns r
    WHERE r.tenant_id=NEW.tenant_id AND r.facility_id=NEW.facility_id
      AND r.return_movement_id=NEW.id AND r.disposition='QUARANTINED'
  ) THEN
    RAISE EXCEPTION 'Quarantine stock movements must be linked to an immutable dispense return record' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $;
CREATE CONSTRAINT TRIGGER trg_pharmacy_quarantine_return_record
  AFTER INSERT ON public.pharmacy_movements
  DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW WHEN (NEW.kind='QUARANTINE_IN')
  EXECUTE FUNCTION public.medhub_require_quarantine_return_record();

CREATE OR REPLACE FUNCTION public.medhub_validate_pharmacy_dispense_return()
RETURNS trigger LANGUAGE plpgsql AS $
DECLARE
  original_kind text;
  original_lot uuid;
  original_quantity numeric(12,3);
  original_dispenser uuid;
  return_kind text;
  return_lot uuid;
  return_quantity numeric(12,3);
  returned_before numeric(12,3);
  policy_allow_restock boolean;
  policy_require_integrity boolean;
BEGIN
  SELECT kind,lot_id,quantity,created_by INTO original_kind,original_lot,original_quantity,original_dispenser
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.original_movement_id FOR UPDATE;
  SELECT kind,lot_id,quantity INTO return_kind,return_lot,return_quantity
  FROM public.pharmacy_movements
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.return_movement_id;
  SELECT coalesce(sum(quantity),0) INTO returned_before
  FROM public.pharmacy_dispense_returns
  WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND original_movement_id=NEW.original_movement_id;

  IF original_kind<>'DISPENSE' OR original_lot<>return_lot OR return_quantity<>NEW.quantity
     OR returned_before+NEW.quantity>original_quantity OR NEW.unadministered_confirmed IS DISTINCT FROM true THEN
    RAISE EXCEPTION 'Return must match an unadministered, unreturned quantity from the original dispense movement' USING ERRCODE='23514';
  END IF;

  IF NEW.disposition='RESTOCKED' THEN
    SELECT allow_restock_sealed_unopened,require_storage_integrity
      INTO policy_allow_restock,policy_require_integrity
    FROM public.pharmacy_return_policies
    WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND status='APPROVED';
    IF return_kind<>'ADJUST_IN' OR NOT coalesce(policy_allow_restock,false)
       OR NEW.condition<>'SEALED_UNOPENED'
       OR (coalesce(policy_require_integrity,true) AND NEW.storage_integrity_confirmed IS DISTINCT FROM true)
       OR NEW.restock_approved_by IS NULL OR NEW.restock_approved_by=original_dispenser
       OR NEW.restock_approved_at IS NULL OR NEW.restock_approval_note IS NULL
       OR length(trim(NEW.restock_approval_note))=0 THEN
      RAISE EXCEPTION 'Restocking requires an approved facility policy, sealed unopened stock, storage integrity and independent pharmacist attestation' USING ERRCODE='23514';
    END IF;
  ELSE
    IF return_kind<>'QUARANTINE_IN' OR NEW.restock_approved_by IS NOT NULL
       OR NEW.restock_approved_at IS NOT NULL OR NEW.restock_approval_note IS NOT NULL THEN
      RAISE EXCEPTION 'Non-restockable returns must enter quarantine without increasing available stock' USING ERRCODE='23514';
    END IF;
  END IF;
  RETURN NEW;
END $$;
