-- V39: governed identity, representative authority, consent history and audited exports.
-- This migration creates durable workflow records. Runtime APIs must enforce the
-- permissions below and must not expose raw evidence or export object keys.

ALTER TABLE patient_duplicate_reviews
  ADD CONSTRAINT uq_duplicate_review_tenant_facility_id UNIQUE (tenant_id,facility_id,id),
  ADD COLUMN IF NOT EXISTS proposed_by UUID REFERENCES app_users(id),
  ADD COLUMN IF NOT EXISTS proposal_reason TEXT,
  ADD COLUMN IF NOT EXISTS approved_by UUID REFERENCES app_users(id),
  ADD COLUMN IF NOT EXISTS approved_at TIMESTAMPTZ,
  ADD COLUMN IF NOT EXISTS merge_executed_at TIMESTAMPTZ,
  ADD COLUMN IF NOT EXISTS merge_history_id UUID,
  ADD CONSTRAINT ck_duplicate_review_approval_separation
    CHECK (approved_by IS NULL OR proposed_by IS NULL OR approved_by <> proposed_by);

CREATE TABLE patient_merge_requests (
  id UUID NOT NULL DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  duplicate_review_id UUID NOT NULL,
  surviving_patient_id UUID NOT NULL,
  merged_patient_id UUID NOT NULL,
  proposed_by UUID NOT NULL REFERENCES app_users(id),
  proposal_reason TEXT NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'PENDING_APPROVAL'
    CHECK (status IN ('PENDING_APPROVAL','APPROVED','REJECTED','EXECUTED','BLOCKED')),
  approved_by UUID REFERENCES app_users(id),
  approval_reason TEXT,
  approved_at TIMESTAMPTZ,
  executed_at TIMESTAMPTZ,
  blocked_reason_code VARCHAR(80),
  merge_history_id UUID,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id,id),
  FOREIGN KEY (tenant_id,facility_id,duplicate_review_id)
    REFERENCES patient_duplicate_reviews(tenant_id,facility_id,id),
  FOREIGN KEY (tenant_id,facility_id,surviving_patient_id)
    REFERENCES patient_records(tenant_id,facility_id,id),
  FOREIGN KEY (tenant_id,facility_id,merged_patient_id)
    REFERENCES patient_records(tenant_id,facility_id,id),
  CHECK (surviving_patient_id <> merged_patient_id),
  CHECK (approved_by IS NULL OR approved_by <> proposed_by),
  CHECK ((status IN ('APPROVED','EXECUTED') AND approved_by IS NOT NULL AND approved_at IS NOT NULL)
      OR status NOT IN ('APPROVED','EXECUTED')),
  CHECK ((status='EXECUTED' AND executed_at IS NOT NULL AND merge_history_id IS NOT NULL)
      OR status<>'EXECUTED')
);
CREATE UNIQUE INDEX uq_patient_merge_one_pending
  ON patient_merge_requests(tenant_id,duplicate_review_id)
  WHERE status IN ('PENDING_APPROVAL','APPROVED');

-- A representative authority is distinct from an emergency contact. Scope is
-- explicit, time-bound, revocable, and verified by a different staff member.
CREATE TABLE patient_representative_authorities (
  id UUID NOT NULL DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  patient_id UUID NOT NULL,
  relationship_id UUID NOT NULL,
  authority_type VARCHAR(32) NOT NULL
    CHECK (authority_type IN ('PARENTAL_RESPONSIBILITY','LEGAL_GUARDIAN','COURT_APPOINTED','PATIENT_DELEGATE','OTHER_VERIFIED')),
  scopes TEXT[] NOT NULL CHECK (cardinality(scopes)>0 AND scopes <@ ARRAY[
    'APPOINTMENT_ASSISTANCE','REGISTRATION_ASSISTANCE','COMMUNICATION','RECORD_ACCESS','PORTAL_PROXY','CONSENT_DECISION'
  ]::TEXT[]),
  evidence_reference VARCHAR(240),
  verification_method VARCHAR(40) NOT NULL
    CHECK (verification_method IN ('DOCUMENT_REVIEW','FACILITY_ATTESTATION','COURT_ORDER','OTHER_APPROVED')),
  verified_by UUID NOT NULL REFERENCES app_users(id),
  verified_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  valid_from TIMESTAMPTZ NOT NULL DEFAULT now(),
  valid_until TIMESTAMPTZ,
  revoked_by UUID REFERENCES app_users(id),
  revoked_at TIMESTAMPTZ,
  revocation_reason TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id,id),
  FOREIGN KEY (tenant_id,facility_id,patient_id)
    REFERENCES patient_records(tenant_id,facility_id,id),
  FOREIGN KEY (tenant_id,relationship_id)
    REFERENCES patient_relationships(tenant_id,id),
  CHECK (valid_until IS NULL OR valid_until>valid_from),
  CHECK ((revoked_at IS NULL AND revoked_by IS NULL) OR (revoked_at IS NOT NULL AND revoked_by IS NOT NULL))
);
CREATE INDEX idx_representative_authority_active
  ON patient_representative_authorities(tenant_id,facility_id,patient_id,valid_until)
  WHERE revoked_at IS NULL;

-- Consent is an append-only event stream. Current state is derived from the
-- latest event for a patient, purpose and consent type; history is never updated.
CREATE TABLE patient_consent_events (
  id UUID NOT NULL DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  patient_id UUID NOT NULL,
  consent_type VARCHAR(60) NOT NULL,
  purpose_code VARCHAR(80) NOT NULL,
  status VARCHAR(20) NOT NULL CHECK (status IN ('GRANTED','REFUSED','WITHDRAWN','EXPIRED')),
  scope JSONB NOT NULL DEFAULT '{}'::jsonb,
  policy_version VARCHAR(40) NOT NULL,
  form_version VARCHAR(40),
  captured_by UUID NOT NULL REFERENCES app_users(id),
  representative_authority_id UUID,
  capture_method VARCHAR(32) NOT NULL
    CHECK (capture_method IN ('IN_PERSON','PAPER_DIGITIZED','PATIENT_PORTAL','AUTHORIZED_PROXY')),
  evidence_reference VARCHAR(240),
  effective_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  expires_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id,id),
  FOREIGN KEY (tenant_id,facility_id,patient_id)
    REFERENCES patient_records(tenant_id,facility_id,id),
  FOREIGN KEY (tenant_id,representative_authority_id)
    REFERENCES patient_representative_authorities(tenant_id,id),
  CHECK (expires_at IS NULL OR expires_at>effective_at)
);
CREATE INDEX idx_consent_events_current
  ON patient_consent_events(tenant_id,facility_id,patient_id,consent_type,purpose_code,effective_at DESC);

CREATE FUNCTION public.medhub_reject_consent_event_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'Patient consent events are append-only';
END $$;
CREATE TRIGGER trg_consent_events_append_only
  BEFORE UPDATE OR DELETE ON patient_consent_events
  FOR EACH ROW EXECUTE FUNCTION public.medhub_reject_consent_event_mutation();

-- Report export requests are authorization decisions and audit records, not
-- public file URLs. Object storage remains private; download tokens are short-lived.
CREATE TABLE report_export_requests (
  id UUID NOT NULL DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  requested_by UUID NOT NULL REFERENCES app_users(id),
  report_type VARCHAR(80) NOT NULL,
  purpose TEXT NOT NULL,
  requested_format VARCHAR(12) NOT NULL CHECK (requested_format IN ('CSV','PDF','XLSX')),
  filters JSONB NOT NULL DEFAULT '{}'::jsonb,
  allowed_columns TEXT[] NOT NULL,
  policy_version VARCHAR(40) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'REQUESTED'
    CHECK (status IN ('REQUESTED','GENERATING','READY','FAILED','EXPIRED','REVOKED')),
  row_count BIGINT CHECK (row_count IS NULL OR row_count>=0),
  object_key TEXT,
  checksum_sha256 CHAR(64),
  generated_at TIMESTAMPTZ,
  expires_at TIMESTAMPTZ,
  failure_code VARCHAR(80),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id,id),
  FOREIGN KEY (tenant_id,facility_id) REFERENCES facilities(tenant_id,id),
  CHECK ((status='READY' AND object_key IS NOT NULL AND checksum_sha256 IS NOT NULL
      AND generated_at IS NOT NULL AND expires_at IS NOT NULL)
      OR status<>'READY')
);
CREATE INDEX idx_report_exports_work ON report_export_requests(tenant_id,status,created_at);
CREATE TABLE report_export_download_events (
  id UUID NOT NULL DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  export_id UUID NOT NULL,
  downloaded_by UUID NOT NULL REFERENCES app_users(id),
  outcome VARCHAR(20) NOT NULL CHECK (outcome IN ('SUCCESS','DENIED','EXPIRED','REVOKED','FAILURE')),
  reason_code VARCHAR(80),
  downloaded_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id,id),
  FOREIGN KEY (tenant_id,export_id) REFERENCES report_export_requests(tenant_id,id),
  FOREIGN KEY (tenant_id,facility_id) REFERENCES facilities(tenant_id,id)
);
CREATE FUNCTION public.medhub_reject_export_download_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'Report export download events are append-only';
END $$;
CREATE TRIGGER trg_export_download_events_append_only
  BEFORE UPDATE OR DELETE ON report_export_download_events
  FOR EACH ROW EXECUTE FUNCTION public.medhub_reject_export_download_mutation();

-- Tenant RLS: app.tenant_id is set by the authenticated request transaction.
DO $$
DECLARE t TEXT;
BEGIN
  FOREACH t IN ARRAY ARRAY[
    'patient_merge_requests','patient_representative_authorities',
    'patient_consent_events','report_export_requests','report_export_download_events'
  ] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY',t);
    EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY',t);
    EXECUTE format(
      'CREATE POLICY %I ON public.%I USING (tenant_id = NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK (tenant_id = NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid)',
      t||'_tenant_isolation',t);
  END LOOP;
END $$;

INSERT INTO public.permission_catalog(permission_key,description) VALUES
 ('patient.duplicate.review','Review potential duplicate patient records'),
 ('patient.duplicate.merge.propose','Propose a patient record merge'),
 ('patient.duplicate.merge.approve','Independently approve a patient record merge'),
 ('patient.representative.manage','Create and revoke verified guardian/proxy authority'),
 ('patient.consent.read','Read patient consent history'),
 ('patient.consent.capture','Record patient consent decisions'),
 ('report.export.request','Request a minimum-necessary report export'),
 ('report.export.download','Download an authorized report export')
ON CONFLICT(permission_key) DO NOTHING;

-- Least privilege: reception can flag duplicates, but only authorized facility
-- administrators can propose; approval is separately assigned to governance.
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT r.tenant_id,r.id,p.permission_key
FROM public.tenant_roles r
JOIN (VALUES
 ('RECEPTIONIST','patient.duplicate.review'),
 ('FACILITY_ADMIN','patient.duplicate.review'),
 ('FACILITY_ADMIN','patient.duplicate.merge.propose'),
 ('ORGANIZATION_OWNER','patient.duplicate.merge.propose'),
 ('ORGANIZATION_OWNER','patient.duplicate.merge.approve'),
 ('FACILITY_ADMIN','patient.representative.manage'),
 ('CLINICIAN','patient.consent.read'),
 ('CLINICIAN','patient.consent.capture'),
 ('FACILITY_ADMIN','patient.consent.read'),
 ('FACILITY_ADMIN','patient.consent.capture'),
 ('FACILITY_ADMIN','report.export.request'),
 ('ORGANIZATION_OWNER','report.export.request'),
 ('FACILITY_ADMIN','report.export.download'),
 ('ORGANIZATION_OWNER','report.export.download')
) AS p(role_key,permission_key) ON p.role_key=r.role_key
ON CONFLICT DO NOTHING;

-- Application roles receive table access through the established migration
-- grants. Do not grant direct mutation of immutable event tables to end users.
