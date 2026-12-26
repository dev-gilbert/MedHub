-- V44: indexes supporting provenance-preserving merged-patient history reads.
-- Original patient_id values are intentionally retained on all source records.
CREATE INDEX idx_merge_history_survivor_chain
  ON patient_merge_history(tenant_id,facility_id,surviving_patient_id,merged_patient_id);

CREATE INDEX idx_invoice_patient_history
  ON invoices(tenant_id,facility_id,patient_id,issued_at DESC,created_at DESC);

CREATE INDEX idx_appointment_patient_history
  ON appointments(tenant_id,facility_id,patient_id,starts_at DESC);

CREATE INDEX idx_encounter_patient_history
  ON encounters(tenant_id,facility_id,patient_id,started_at DESC);

CREATE INDEX idx_triage_patient_history
  ON triage_observations(tenant_id,facility_id,patient_id,observed_at DESC);

CREATE INDEX idx_order_patient_history
  ON clinical_orders(tenant_id,facility_id,patient_id,ordered_at DESC);
