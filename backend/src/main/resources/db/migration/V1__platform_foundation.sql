CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE organizations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    legal_name VARCHAR(200) NOT NULL,
    display_name VARCHAR(160) NOT NULL,
    country_code CHAR(2) NOT NULL DEFAULT 'RW',
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ACTIVE', 'SUSPENDED', 'CLOSED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_organizations_id_tenant UNIQUE (id)
);

CREATE TABLE facilities (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    code VARCHAR(40) NOT NULL,
    name VARCHAR(180) NOT NULL,
    facility_type VARCHAR(32) NOT NULL
        CHECK (facility_type IN ('HOSPITAL', 'CLINIC', 'HEALTH_CENTRE', 'DISPENSARY', 'OTHER')),
    status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE', 'INACTIVE')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT fk_facilities_organization
        FOREIGN KEY (tenant_id) REFERENCES organizations (id),
    CONSTRAINT uq_facilities_tenant_code UNIQUE (tenant_id, code)
);

CREATE TABLE app_users (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identity_issuer VARCHAR(500) NOT NULL,
    identity_subject VARCHAR(255) NOT NULL,
    email VARCHAR(320),
    display_name VARCHAR(180),
    status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DEPROVISIONED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_app_users_external_identity UNIQUE (identity_issuer, identity_subject)
);

CREATE TABLE tenant_memberships (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES organizations (id),
    user_id UUID NOT NULL REFERENCES app_users (id),
    membership_status VARCHAR(24) NOT NULL DEFAULT 'INVITED'
        CHECK (membership_status IN ('INVITED', 'ACTIVE', 'SUSPENDED', 'REVOKED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, user_id),
    UNIQUE (tenant_id, id)
);

CREATE TABLE facility_memberships (
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    membership_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, facility_id, membership_id),
    FOREIGN KEY (tenant_id, facility_id)
        REFERENCES facilities (tenant_id, id),
    FOREIGN KEY (tenant_id, membership_id)
        REFERENCES tenant_memberships (tenant_id, id)
);

CREATE TABLE audit_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID REFERENCES organizations (id),
    actor_user_id UUID REFERENCES app_users (id),
    facility_id UUID,
    action VARCHAR(120) NOT NULL,
    resource_type VARCHAR(120) NOT NULL,
    resource_id VARCHAR(160),
    outcome VARCHAR(24) NOT NULL CHECK (outcome IN ('SUCCESS', 'DENIED', 'FAILURE')),
    reason_code VARCHAR(120),
    correlation_id VARCHAR(120),
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    FOREIGN KEY (tenant_id, facility_id)
        REFERENCES facilities (tenant_id, id)
);

CREATE INDEX idx_facilities_tenant_status ON facilities (tenant_id, status);
CREATE INDEX idx_memberships_user_status ON tenant_memberships (user_id, membership_status);
CREATE INDEX idx_audit_tenant_time ON audit_events (tenant_id, occurred_at DESC);
CREATE INDEX idx_audit_resource ON audit_events (tenant_id, resource_type, resource_id);

-- Tenant-owned access is fail-closed until the application sets app.tenant_id
-- transaction-locally after resolving an authenticated membership.
ALTER TABLE facilities ENABLE ROW LEVEL SECURITY;
ALTER TABLE facilities FORCE ROW LEVEL SECURITY;
CREATE POLICY facilities_tenant_isolation ON facilities
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE tenant_memberships ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_memberships FORCE ROW LEVEL SECURITY;
CREATE POLICY memberships_tenant_isolation ON tenant_memberships
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE facility_memberships ENABLE ROW LEVEL SECURITY;
ALTER TABLE facility_memberships FORCE ROW LEVEL SECURITY;
CREATE POLICY facility_memberships_tenant_isolation ON facility_memberships
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE audit_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit_events FORCE ROW LEVEL SECURITY;
CREATE POLICY audit_events_tenant_isolation ON audit_events
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

-- The runtime role must not own these tables and must not have BYPASSRLS.
-- Provision separate migration and runtime database roles before deployment.
