-- Phase 2.5: explicit triage handoff acknowledgement and payment reference uniqueness.

ALTER TABLE triage_observations
  ADD COLUMN handoff_acknowledged_by UUID REFERENCES app_users(id),
  ADD COLUMN handoff_acknowledged_at TIMESTAMPTZ,
  ADD CONSTRAINT ck_triage_handoff_pair
    CHECK ((handoff_acknowledged_by IS NULL)=(handoff_acknowledged_at IS NULL)),
  ADD CONSTRAINT ck_triage_handoff_target
    CHECK (handoff_acknowledged_by IS NULL OR handoff_to IS NOT NULL),
  ADD CONSTRAINT ck_triage_escalation_handoff
    CHECK ((escalation_reason IS NULL AND handoff_to IS NULL) OR
           (escalation_reason IS NOT NULL AND handoff_to IS NOT NULL));

CREATE UNIQUE INDEX uq_payment_external_reference
  ON payments(tenant_id,facility_id,method,external_reference)
  WHERE external_reference IS NOT NULL;

CREATE FUNCTION medhub_prevent_triage_handoff_rewrite() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.handoff_acknowledged_at IS NOT NULL AND (
    NEW.handoff_acknowledged_at IS DISTINCT FROM OLD.handoff_acknowledged_at OR
    NEW.handoff_acknowledged_by IS DISTINCT FROM OLD.handoff_acknowledged_by
  ) THEN
    RAISE EXCEPTION 'Triage handoff acknowledgement is immutable' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_triage_handoff_ack_immutable
BEFORE UPDATE ON triage_observations
FOR EACH ROW EXECUTE FUNCTION medhub_prevent_triage_handoff_rewrite();
