-- Phase 2.1: outpatient clinical and revenue-cycle foundations.
-- All tenant-owned rows are protected by forced RLS. The application must set
-- app.tenant_id transaction-locally and separately enforce facility permissions.
-- Clinical state is deliberately independent from invoice/payment state.

-- Composite keys make facility scope part of every cross-resource relationship.
-- These unique constraints are intentionally explicit even where id is globally
-- unique within a tenant, so a foreign key cannot cross a facility boundary.
ALTER TABLE service_points
  ADD CONSTRAINT uq_service_points_tenant_facility_id UNIQUE (tenant_id,facility_id,id),
  ADD CONSTRAINT uq_service_points_tenant_facility_department_id UNIQUE (tenant_id,facility_id,department_id,id);
ALTER TABLE provider_schedules
  ADD CONSTRAINT uq_provider_schedules_tenant_facility_id UNIQUE (tenant_id,facility_id,id);
ALTER TABLE appointments
  ADD CONSTRAINT uq_appointments_tenant_facility_id UNIQUE (tenant_id,facility_id,id);
ALTER TABLE queue_tickets
  ADD CONSTRAINT uq_queue_tickets_tenant_facility_id UNIQUE (tenant_id,facility_id,id);
ALTER TABLE encounters
  ADD CONSTRAINT uq_encounters_tenant_facility_id UNIQUE (tenant_id,facility_id,id);
ALTER TABLE invoices
  ADD CONSTRAINT uq_invoices_tenant_facility_id UNIQUE (tenant_id,facility_id,id);


CREATE TABLE numbering_sequences (
    tenant_id UUID NOT NULL REFERENCES organizations(id),
    facility_id UUID NOT NULL,
    sequence_key VARCHAR(60) NOT NULL,
    prefix VARCHAR(24) NOT NULL,
    next_value BIGINT NOT NULL DEFAULT 1 CHECK (next_value > 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, facility_id, sequence_key),
    FOREIGN KEY (tenant_id, facility_id) REFERENCES facilities(tenant_id, id)
);

CREATE TABLE patient_records (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    medical_record_number VARCHAR(80) NOT NULL,
    given_name VARCHAR(120) NOT NULL,
    middle_name VARCHAR(120),
    family_name VARCHAR(120) NOT NULL,
    date_of_birth DATE,
    birth_date_estimated BOOLEAN NOT NULL DEFAULT FALSE,
    administrative_sex VARCHAR(24) CHECK (administrative_sex IN ('FEMALE','MALE','INTERSEX','UNKNOWN','NOT_RECORDED')),
    gender_identity VARCHAR(80),
    phone VARCHAR(40),
    email VARCHAR(320),
    address_line VARCHAR(240),
    district VARCHAR(120),
    province VARCHAR(120),
    country_code CHAR(2) NOT NULL DEFAULT 'RW',
    marital_status VARCHAR(24),
    occupation VARCHAR(120),
    preferred_language VARCHAR(12) NOT NULL DEFAULT 'en',
    deceased_at TIMESTAMPTZ,
    record_status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE'
      CHECK (record_status IN ('ACTIVE','MERGED','INACTIVE','DECEASED')),
    merged_into_patient_id UUID,
    created_by UUID NOT NULL REFERENCES app_users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    UNIQUE (tenant_id,facility_id,id),
    UNIQUE (tenant_id,medical_record_number),
    FOREIGN KEY (tenant_id,facility_id) REFERENCES facilities(tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,merged_into_patient_id)
      REFERENCES patient_records(tenant_id,facility_id,id),
    CHECK ((record_status='MERGED' AND merged_into_patient_id IS NOT NULL)
        OR (record_status<>'MERGED' AND merged_into_patient_id IS NULL))
);
CREATE INDEX idx_patient_search_name ON patient_records
  (tenant_id,facility_id,lower(family_name),lower(given_name)) WHERE record_status='ACTIVE';
CREATE INDEX idx_patient_search_dob ON patient_records(tenant_id,facility_id,date_of_birth);
CREATE INDEX idx_patient_phone ON patient_records(tenant_id,facility_id,phone);

CREATE TABLE patient_identifiers (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    patient_id UUID NOT NULL,
    identifier_type VARCHAR(40) NOT NULL,
    assigning_authority VARCHAR(120) NOT NULL DEFAULT 'LOCAL',
    identifier_value VARCHAR(160) NOT NULL,
    normalized_value VARCHAR(160) NOT NULL,
    is_primary BOOLEAN NOT NULL DEFAULT FALSE,
    issued_at DATE,
    expires_at DATE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,patient_id)
      REFERENCES patient_records(tenant_id,facility_id,id),
    UNIQUE (tenant_id,assigning_authority,identifier_type,normalized_value),
    CHECK (expires_at IS NULL OR issued_at IS NULL OR expires_at >= issued_at)
);
CREATE INDEX idx_patient_identifiers_patient ON patient_identifiers(tenant_id,patient_id);

CREATE TABLE patient_relationships (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    patient_id UUID NOT NULL,
    related_patient_id UUID,
    relationship_type VARCHAR(32) NOT NULL CHECK (relationship_type IN
      ('GUARDIAN','PARENT','CHILD','SPOUSE','CAREGIVER','EMERGENCY_CONTACT','PROXY')),
    contact_name VARCHAR(180),
    contact_phone VARCHAR(40),
    valid_from TIMESTAMPTZ NOT NULL DEFAULT now(),
    valid_until TIMESTAMPTZ,
    authorization_scope VARCHAR(40) NOT NULL DEFAULT 'CONTACT_ONLY'
      CHECK (authorization_scope IN ('CONTACT_ONLY','APPOINTMENTS','RECORD_ACCESS','PORTAL_PROXY')),
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,related_patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    CHECK (valid_until IS NULL OR valid_until > valid_from),
    CHECK (related_patient_id IS NOT NULL OR contact_name IS NOT NULL)
);

CREATE TABLE patient_consents (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    patient_id UUID NOT NULL,
    consent_type VARCHAR(60) NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('GRANTED','REFUSED','WITHDRAWN','EXPIRED')),
    purpose TEXT NOT NULL,
    captured_by UUID NOT NULL REFERENCES app_users(id),
    representative_relationship_id UUID,
    captured_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    valid_until TIMESTAMPTZ,
    withdrawn_at TIMESTAMPTZ,
    evidence_reference VARCHAR(240),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,representative_relationship_id) REFERENCES patient_relationships(tenant_id,id),
    CHECK (valid_until IS NULL OR valid_until > captured_at)
);

CREATE TABLE patient_duplicate_reviews (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    candidate_patient_id UUID NOT NULL,
    possible_match_patient_id UUID NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'OPEN'
      CHECK (status IN ('OPEN','CONFIRMED_DUPLICATE','NOT_DUPLICATE','ESCALATED')),
    match_basis JSONB NOT NULL DEFAULT '[]'::jsonb,
    reviewer_user_id UUID REFERENCES app_users(id),
    review_reason TEXT,
    reviewed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,candidate_patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,possible_match_patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    CHECK (candidate_patient_id <> possible_match_patient_id),
    CHECK ((status='OPEN' AND reviewed_at IS NULL) OR (status<>'OPEN' AND reviewed_at IS NOT NULL))
);
CREATE UNIQUE INDEX uq_open_duplicate_pair ON patient_duplicate_reviews
  (tenant_id,LEAST(candidate_patient_id,possible_match_patient_id),
   GREATEST(candidate_patient_id,possible_match_patient_id)) WHERE status='OPEN';

CREATE TABLE patient_merge_history (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    surviving_patient_id UUID NOT NULL,
    merged_patient_id UUID NOT NULL,
    reason TEXT NOT NULL,
    approved_by UUID NOT NULL REFERENCES app_users(id),
    executed_by UUID NOT NULL REFERENCES app_users(id),
    provenance JSONB NOT NULL DEFAULT '{}'::jsonb,
    merged_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,surviving_patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,merged_patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    CHECK (surviving_patient_id <> merged_patient_id)
);

CREATE TABLE service_catalog (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    department_id UUID,
    service_code VARCHAR(60) NOT NULL,
    display_name VARCHAR(180) NOT NULL,
    description TEXT,
    category VARCHAR(40) NOT NULL CHECK (category IN ('CONSULTATION','PROCEDURE','LABORATORY','IMAGING','OTHER')),
    default_price NUMERIC(14,2) NOT NULL DEFAULT 0 CHECK (default_price >= 0),
    currency CHAR(3) NOT NULL DEFAULT 'RWF',
    billing_policy VARCHAR(12) NOT NULL DEFAULT 'PREPAID' CHECK (billing_policy IN ('PREPAID','POSTPAID')),
    requires_order BOOLEAN NOT NULL DEFAULT TRUE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    effective_from DATE NOT NULL DEFAULT current_date,
    effective_until DATE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id) REFERENCES facilities(tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,department_id) REFERENCES departments(tenant_id,facility_id,id),
    UNIQUE (tenant_id,facility_id,service_code),
    CHECK (effective_until IS NULL OR effective_until >= effective_from)
);

CREATE TABLE facility_billing_policies (
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    default_policy VARCHAR(12) NOT NULL DEFAULT 'PREPAID' CHECK (default_policy IN ('PREPAID','POSTPAID')),
    allow_postpaid_override BOOLEAN NOT NULL DEFAULT FALSE,
    require_payment_before_service BOOLEAN NOT NULL DEFAULT TRUE,
    currency CHAR(3) NOT NULL DEFAULT 'RWF',
    updated_by UUID NOT NULL REFERENCES app_users(id),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,facility_id),
    FOREIGN KEY (tenant_id,facility_id) REFERENCES facilities(tenant_id,id)
);

CREATE TABLE provider_schedules (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    department_id UUID NOT NULL,
    service_point_id UUID,
    provider_user_id UUID REFERENCES app_users(id),
    resource_key VARCHAR(100),
    weekday SMALLINT NOT NULL CHECK (weekday BETWEEN 0 AND 6),
    starts_at TIME NOT NULL,
    ends_at TIME NOT NULL,
    slot_minutes SMALLINT NOT NULL CHECK (slot_minutes BETWEEN 5 AND 480),
    effective_from DATE NOT NULL,
    effective_until DATE,
    timezone VARCHAR(80) NOT NULL DEFAULT 'Africa/Kigali',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,department_id) REFERENCES departments(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,department_id,service_point_id)
      REFERENCES service_points(tenant_id,facility_id,department_id,id),
    CHECK (ends_at > starts_at),
    CHECK (effective_until IS NULL OR effective_until >= effective_from)
);

CREATE TABLE appointments (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    patient_id UUID NOT NULL,
    department_id UUID NOT NULL,
    service_point_id UUID,
    provider_user_id UUID REFERENCES app_users(id),
    schedule_id UUID,
    appointment_number VARCHAR(80) NOT NULL,
    appointment_type VARCHAR(16) NOT NULL CHECK (appointment_type IN ('BOOKED','WALK_IN')),
    status VARCHAR(20) NOT NULL DEFAULT 'BOOKED'
      CHECK (status IN ('BOOKED','CONFIRMED','CHECKED_IN','IN_SERVICE','COMPLETED','CANCELLED','NO_SHOW')),
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at TIMESTAMPTZ NOT NULL,
    reason TEXT,
    cancellation_reason TEXT,
    created_by UUID NOT NULL REFERENCES app_users(id),
    checked_in_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,department_id) REFERENCES departments(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,department_id,service_point_id)
      REFERENCES service_points(tenant_id,facility_id,department_id,id),
    FOREIGN KEY (tenant_id,facility_id,schedule_id) REFERENCES provider_schedules(tenant_id,facility_id,id),
    UNIQUE (tenant_id,facility_id,appointment_number),
    CHECK (ends_at > starts_at),
    CHECK ((status <> 'CANCELLED') OR cancellation_reason IS NOT NULL)
);
CREATE INDEX idx_appointments_worklist ON appointments(tenant_id,facility_id,starts_at,status);
CREATE INDEX idx_appointments_patient ON appointments(tenant_id,patient_id,starts_at DESC);

CREATE TABLE queue_tickets (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    appointment_id UUID,
    patient_id UUID NOT NULL,
    service_point_id UUID NOT NULL,
    ticket_number VARCHAR(40) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'WAITING'
      CHECK (status IN ('WAITING','CALLED','IN_SERVICE','COMPLETED','CANCELLED','LEFT')),
    priority_code VARCHAR(32) NOT NULL DEFAULT 'ROUTINE',
    arrived_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    called_at TIMESTAMPTZ,
    service_started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    created_by UUID NOT NULL REFERENCES app_users(id),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,appointment_id) REFERENCES appointments(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,service_point_id) REFERENCES service_points(tenant_id,facility_id,id),
    UNIQUE (tenant_id,facility_id,service_point_id,ticket_number)
);
CREATE INDEX idx_queue_active ON queue_tickets(tenant_id,facility_id,service_point_id,arrived_at)
 WHERE status IN ('WAITING','CALLED','IN_SERVICE');

CREATE TABLE triage_observations (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    patient_id UUID NOT NULL,
    appointment_id UUID,
    queue_ticket_id UUID,
    recorded_by UUID NOT NULL REFERENCES app_users(id),
    observed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    temperature_c NUMERIC(4,1) CHECK (temperature_c BETWEEN 25 AND 45),
    systolic_bp SMALLINT CHECK (systolic_bp BETWEEN 40 AND 300),
    diastolic_bp SMALLINT CHECK (diastolic_bp BETWEEN 20 AND 200),
    pulse_bpm SMALLINT CHECK (pulse_bpm BETWEEN 20 AND 250),
    respiratory_rate SMALLINT CHECK (respiratory_rate BETWEEN 4 AND 80),
    oxygen_saturation NUMERIC(5,2) CHECK (oxygen_saturation BETWEEN 0 AND 100),
    weight_kg NUMERIC(6,2) CHECK (weight_kg BETWEEN 0.2 AND 500),
    height_cm NUMERIC(6,2) CHECK (height_cm BETWEEN 20 AND 260),
    pain_score SMALLINT CHECK (pain_score BETWEEN 0 AND 10),
    acuity_code VARCHAR(40),
    protocol_code VARCHAR(60),
    protocol_version VARCHAR(40),
    escalation_reason TEXT,
    handoff_to UUID REFERENCES app_users(id),
    notes TEXT,
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,appointment_id) REFERENCES appointments(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,queue_ticket_id) REFERENCES queue_tickets(tenant_id,facility_id,id),
    CHECK (systolic_bp IS NULL OR diastolic_bp IS NULL OR systolic_bp > diastolic_bp)
);

CREATE TABLE encounters (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    patient_id UUID NOT NULL,
    appointment_id UUID,
    queue_ticket_id UUID,
    encounter_number VARCHAR(80) NOT NULL,
    encounter_type VARCHAR(20) NOT NULL CHECK (encounter_type IN ('OUTPATIENT','EMERGENCY','FOLLOW_UP')),
    status VARCHAR(20) NOT NULL DEFAULT 'OPEN'
      CHECK (status IN ('OPEN','IN_PROGRESS','COMPLETED','CANCELLED')),
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ended_at TIMESTAMPTZ,
    attending_user_id UUID REFERENCES app_users(id),
    created_by UUID NOT NULL REFERENCES app_users(id),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,appointment_id) REFERENCES appointments(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,queue_ticket_id) REFERENCES queue_tickets(tenant_id,facility_id,id),
    UNIQUE (tenant_id,facility_id,encounter_number),
    CHECK ((status IN ('COMPLETED','CANCELLED')) = (ended_at IS NOT NULL))
);
CREATE INDEX idx_encounter_patient ON encounters(tenant_id,patient_id,started_at DESC);

CREATE TABLE encounter_notes (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    encounter_id UUID NOT NULL,
    note_type VARCHAR(32) NOT NULL CHECK (note_type IN ('HISTORY','EXAMINATION','ASSESSMENT','PLAN','PROGRESS','DISCHARGE')),
    version_number INTEGER NOT NULL CHECK (version_number > 0),
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','SIGNED','AMENDED')),
    content TEXT NOT NULL,
    created_by UUID NOT NULL REFERENCES app_users(id),
    signed_by UUID REFERENCES app_users(id),
    signed_at TIMESTAMPTZ,
    amends_note_id UUID,
    amendment_reason TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,encounter_id) REFERENCES encounters(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,amends_note_id) REFERENCES encounter_notes(tenant_id,id),
    UNIQUE (tenant_id,encounter_id,note_type,version_number),
    CHECK ((status='DRAFT' AND signed_at IS NULL AND signed_by IS NULL)
        OR (status IN ('SIGNED','AMENDED') AND signed_at IS NOT NULL AND signed_by IS NOT NULL)),
    CHECK ((status<>'AMENDED') OR (amends_note_id IS NOT NULL AND amendment_reason IS NOT NULL))
);

CREATE TABLE encounter_diagnoses (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    encounter_id UUID NOT NULL,
    code_system VARCHAR(40) NOT NULL,
    code VARCHAR(40) NOT NULL,
    display_text VARCHAR(240) NOT NULL,
    diagnosis_type VARCHAR(16) NOT NULL CHECK (diagnosis_type IN ('PRIMARY','SECONDARY','DIFFERENTIAL')),
    clinical_status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (clinical_status IN ('ACTIVE','RESOLVED','REFUTED')),
    recorded_by UUID NOT NULL REFERENCES app_users(id),
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,encounter_id) REFERENCES encounters(tenant_id,facility_id,id)
);
CREATE UNIQUE INDEX uq_encounter_primary_diagnosis ON encounter_diagnoses(tenant_id,encounter_id)
 WHERE diagnosis_type='PRIMARY' AND clinical_status='ACTIVE';

CREATE TABLE clinical_orders (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    encounter_id UUID NOT NULL,
    patient_id UUID NOT NULL,
    service_id UUID NOT NULL,
    order_number VARCHAR(80) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'REQUESTED'
      CHECK (status IN ('REQUESTED','AUTHORIZED','SCHEDULED','IN_PROGRESS','COMPLETED','CANCELLED','REJECTED')),
    priority_code VARCHAR(24) NOT NULL DEFAULT 'ROUTINE',
    clinical_indication TEXT,
    ordered_by UUID NOT NULL REFERENCES app_users(id),
    authorized_by UUID REFERENCES app_users(id),
    ordered_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,
    cancelled_at TIMESTAMPTZ,
    cancellation_reason TEXT,
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,encounter_id) REFERENCES encounters(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,service_id) REFERENCES service_catalog(tenant_id,id),
    UNIQUE (tenant_id,facility_id,order_number),
    CHECK ((status='COMPLETED') = (completed_at IS NOT NULL)),
    CHECK ((status='CANCELLED') = (cancelled_at IS NOT NULL))
);

CREATE TABLE invoices (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    patient_id UUID NOT NULL,
    encounter_id UUID,
    invoice_number VARCHAR(80) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT'
      CHECK (status IN ('DRAFT','ISSUED','PARTIALLY_PAID','PAID','VOID','REFUNDED')),
    billing_policy VARCHAR(12) NOT NULL CHECK (billing_policy IN ('PREPAID','POSTPAID')),
    currency CHAR(3) NOT NULL DEFAULT 'RWF',
    subtotal NUMERIC(14,2) NOT NULL DEFAULT 0 CHECK (subtotal >= 0),
    tax_total NUMERIC(14,2) NOT NULL DEFAULT 0 CHECK (tax_total >= 0),
    total NUMERIC(14,2) NOT NULL DEFAULT 0 CHECK (total >= 0),
    amount_paid NUMERIC(14,2) NOT NULL DEFAULT 0 CHECK (amount_paid >= 0),
    issued_at TIMESTAMPTZ,
    due_at TIMESTAMPTZ,
    created_by UUID NOT NULL REFERENCES app_users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,encounter_id) REFERENCES encounters(tenant_id,facility_id,id),
    UNIQUE (tenant_id,facility_id,invoice_number),
    CHECK (amount_paid <= total),
    CHECK ((status IN ('DRAFT','VOID') AND issued_at IS NULL) OR (status NOT IN ('DRAFT','VOID') AND issued_at IS NOT NULL))
);

CREATE TABLE invoice_lines (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    invoice_id UUID NOT NULL,
    service_id UUID,
    order_id UUID,
    description VARCHAR(240) NOT NULL,
    quantity NUMERIC(12,3) NOT NULL CHECK (quantity > 0),
    unit_price NUMERIC(14,2) NOT NULL CHECK (unit_price >= 0),
    line_total NUMERIC(14,2) NOT NULL CHECK (line_total >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,invoice_id) REFERENCES invoices(tenant_id,id),
    FOREIGN KEY (tenant_id,service_id) REFERENCES service_catalog(tenant_id,id),
    FOREIGN KEY (tenant_id,order_id) REFERENCES clinical_orders(tenant_id,id)
);

CREATE TABLE payments (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    invoice_id UUID NOT NULL,
    payment_number VARCHAR(80) NOT NULL,
    method VARCHAR(20) NOT NULL CHECK (method IN ('CASH','BANK_TRANSFER','CARD','MOBILE_MONEY','OTHER')),
    status VARCHAR(16) NOT NULL DEFAULT 'POSTED' CHECK (status IN ('POSTED','REVERSED','REFUNDED')),
    amount NUMERIC(14,2) NOT NULL CHECK (amount > 0),
    currency CHAR(3) NOT NULL DEFAULT 'RWF',
    external_reference VARCHAR(160),
    idempotency_key VARCHAR(120) NOT NULL,
    received_by UUID NOT NULL REFERENCES app_users(id),
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    reversal_reason TEXT,
    reversed_by UUID REFERENCES app_users(id),
    reversed_at TIMESTAMPTZ,
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id) REFERENCES facilities(tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,invoice_id) REFERENCES invoices(tenant_id,facility_id,id),
    UNIQUE (tenant_id,facility_id,payment_number),
    UNIQUE (tenant_id,idempotency_key),
    CHECK ((status='POSTED' AND reversed_at IS NULL) OR (status<>'POSTED' AND reversed_at IS NOT NULL AND reversal_reason IS NOT NULL))
);

CREATE TABLE follow_up_tasks (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    patient_id UUID NOT NULL,
    encounter_id UUID,
    due_at TIMESTAMPTZ NOT NULL,
    task_type VARCHAR(40) NOT NULL,
    instructions TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','COMPLETED','CANCELLED','OVERDUE')),
    assigned_to UUID REFERENCES app_users(id),
    completed_at TIMESTAMPTZ,
    completion_note TEXT,
    created_by UUID NOT NULL REFERENCES app_users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,facility_id,patient_id) REFERENCES patient_records(tenant_id,facility_id,id),
    FOREIGN KEY (tenant_id,facility_id,encounter_id) REFERENCES encounters(tenant_id,facility_id,id)
);
CREATE INDEX idx_follow_up_due ON follow_up_tasks(tenant_id,facility_id,due_at,status);

-- Number allocation is atomic and gap-tolerant. Gaps are expected; numbers are
-- never recycled. The caller must hold an authorized tenant/facility context.
CREATE FUNCTION medhub_next_number(p_facility_id UUID,p_sequence_key TEXT)
RETURNS TEXT LANGUAGE plpgsql VOLATILE SECURITY INVOKER
SET search_path = pg_catalog, pg_temp AS $$
DECLARE seq_prefix TEXT; seq_value BIGINT;
BEGIN
  INSERT INTO public.numbering_sequences(tenant_id,facility_id,sequence_key,prefix,next_value)
  VALUES (NULLIF(current_setting('app.tenant_id',true),'')::uuid,p_facility_id,p_sequence_key,
          upper(left(p_sequence_key,4)) || '-',2)
  ON CONFLICT (tenant_id,facility_id,sequence_key)
  DO UPDATE SET next_value=numbering_sequences.next_value+1,updated_at=now()
  RETURNING prefix,next_value-1 INTO seq_prefix,seq_value;
  RETURN seq_prefix || lpad(seq_value::text,8,'0');
END $$;

-- Clinical note immutability: signed/amended versions cannot be edited or
-- deleted. Corrections are new rows linked to the prior signed note.
CREATE FUNCTION medhub_protect_signed_note() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN
    IF OLD.status IN ('SIGNED','AMENDED') THEN
      RAISE EXCEPTION 'Signed clinical notes are immutable';
    END IF;
    RETURN OLD;
  END IF;
  IF OLD.status IN ('SIGNED','AMENDED') THEN
    RAISE EXCEPTION 'Signed clinical notes are immutable; create an amendment';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_protect_signed_note BEFORE UPDATE OR DELETE ON encounter_notes
FOR EACH ROW EXECUTE FUNCTION medhub_protect_signed_note();

-- Every outpatient table uses forced tenant RLS. Facility authorization remains
-- an application-level action/resource/tenant/facility decision as well.
DO $$
DECLARE t TEXT;
BEGIN
  FOREACH t IN ARRAY ARRAY[
    'numbering_sequences','patient_records','patient_identifiers','patient_relationships',
    'patient_consents','patient_duplicate_reviews','patient_merge_history','service_catalog',
    'facility_billing_policies','provider_schedules','appointments','queue_tickets',
    'triage_observations','encounters','encounter_notes','encounter_diagnoses',
    'clinical_orders','invoices','invoice_lines','payments','follow_up_tasks'
  ] LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
    EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
    EXECUTE format('CREATE POLICY %I ON %I USING (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::uuid) WITH CHECK (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::uuid)',t || '_tenant_isolation',t);
  END LOOP;
END $$;

INSERT INTO permission_catalog(permission_key,description) VALUES
 ('patient.read','Search and view patient identity records'),
 ('patient.register','Register and update patient demographics'),
 ('patient.identifier.manage','Manage patient identifiers and relationships'),
 ('patient.duplicate.review','Review potential duplicate patient records'),
 ('patient.merge','Approve and execute patient record merges'),
 ('appointment.read','View appointments and queues'),
 ('appointment.manage','Book, reschedule, cancel and check in appointments'),
 ('queue.manage','Manage walk-in and service queues'),
 ('triage.record','Record observations and escalation handoffs'),
 ('encounter.read','View outpatient encounters and clinical notes'),
 ('encounter.create','Open and manage outpatient encounters'),
 ('encounter.document','Create clinical notes and diagnoses'),
 ('encounter.sign','Sign clinical notes and finalize documentation'),
 ('order.read','View clinical orders'),
 ('order.create','Create and authorize service orders'),
 ('order.cancel','Cancel eligible clinical orders'),
 ('catalog.read','View facility service catalog'),
 ('catalog.manage','Manage service catalog and tariffs'),
 ('billing.read','View invoices, balances and receipts'),
 ('billing.manage','Create and issue invoices'),
 ('billing.policy.manage','Configure facility prepaid/postpaid rules'),
 ('payment.collect','Capture manual patient payments'),
 ('payment.reverse','Reverse or refund payments with reason'),
 ('followup.manage','Create and close patient follow-up tasks'),
 ('report.read','View scoped outpatient operational reports')
ON CONFLICT (permission_key) DO NOTHING;
