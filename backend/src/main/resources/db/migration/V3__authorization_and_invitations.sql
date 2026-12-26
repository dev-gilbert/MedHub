-- Phase 1.2: tenant-scoped authorization and invitation primitives.
-- Permission definitions are global metadata; roles, assignments and invitations are tenant-owned.
CREATE TABLE permission_catalog (
    permission_key VARCHAR(120) PRIMARY KEY,
    description VARCHAR(300) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO permission_catalog (permission_key, description) VALUES
    ('organization.read', 'View organization profile and settings'),
    ('organization.manage', 'Manage organization settings and configuration'),
    ('facility.read', 'View facilities and facility configuration'),
    ('facility.manage', 'Create and manage facilities'),
    ('membership.read', 'View organization memberships'),
    ('membership.invite', 'Invite users to the organization'),
    ('membership.manage', 'Activate, suspend, revoke and manage memberships'),
    ('role.read', 'View roles and permission assignments'),
    ('role.manage', 'Create roles and assign permissions'),
    ('audit.read', 'View security and administrative audit events'),
    ('patient.read', 'View patient identity and demographic records'),
    ('patient.register', 'Register patients and maintain demographic records'),
    ('patient.merge', 'Review and approve patient identity merges'),
    ('appointment.read', 'View appointments and queues'),
    ('appointment.manage', 'Create, change and cancel appointments'),
    ('encounter.read', 'View clinical encounters'),
    ('encounter.create', 'Create clinical encounters'),
    ('encounter.document', 'Create and amend clinical documentation'),
    ('encounter.sign', 'Sign clinical documentation'),
    ('order.read', 'View clinical orders'),
    ('order.create', 'Create clinical orders'),
    ('order.cancel', 'Cancel eligible clinical orders'),
    ('billing.read', 'View billing records'),
    ('billing.manage', 'Create invoices and manage charges'),
    ('payment.collect', 'Collect and record patient payments'),
    ('report.read', 'View authorized operational reports');

CREATE TABLE tenant_roles (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    role_key VARCHAR(80) NOT NULL,
    display_name VARCHAR(120) NOT NULL,
    description VARCHAR(300),
    scope VARCHAR(20) NOT NULL CHECK (scope IN ('ORGANIZATION', 'FACILITY')),
    is_system_template BOOLEAN NOT NULL DEFAULT FALSE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    FOREIGN KEY (tenant_id) REFERENCES organizations (id),
    UNIQUE (tenant_id, role_key)
);

CREATE TABLE tenant_role_permissions (
    tenant_id UUID NOT NULL,
    role_id UUID NOT NULL,
    permission_key VARCHAR(120) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, role_id, permission_key),
    FOREIGN KEY (tenant_id, role_id) REFERENCES tenant_roles (tenant_id, id),
    FOREIGN KEY (permission_key) REFERENCES permission_catalog (permission_key)
);

CREATE TABLE membership_role_assignments (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    membership_id UUID NOT NULL,
    role_id UUID NOT NULL,
    facility_id UUID,
    assigned_by_membership_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at TIMESTAMPTZ,
    PRIMARY KEY (tenant_id, id),
    FOREIGN KEY (tenant_id, membership_id)
        REFERENCES tenant_memberships (tenant_id, id),
    FOREIGN KEY (tenant_id, role_id)
        REFERENCES tenant_roles (tenant_id, id),
    FOREIGN KEY (tenant_id, facility_id)
        REFERENCES facilities (tenant_id, id),
    FOREIGN KEY (tenant_id, assigned_by_membership_id)
        REFERENCES tenant_memberships (tenant_id, id),
    CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);

CREATE INDEX idx_role_assignments_membership
    ON membership_role_assignments (tenant_id, membership_id)
    WHERE revoked_at IS NULL;
CREATE INDEX idx_role_assignments_facility
    ON membership_role_assignments (tenant_id, facility_id)
    WHERE revoked_at IS NULL;

-- Invitations store only a SHA-256 token hash. Raw invitation tokens must be shown
-- once to the delivery adapter and must never be persisted or written to logs.
CREATE TABLE tenant_invitations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    invited_email VARCHAR(320) NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'REVOKED')),
    invited_by_membership_id UUID NOT NULL,
    accepted_by_user_id UUID REFERENCES app_users (id),
    expires_at TIMESTAMPTZ NOT NULL,
    accepted_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id) REFERENCES organizations (id),
    FOREIGN KEY (tenant_id, invited_by_membership_id)
        REFERENCES tenant_memberships (tenant_id, id),
    CHECK (
        (status <> 'ACCEPTED' OR (accepted_at IS NOT NULL AND accepted_by_user_id IS NOT NULL))
        AND (status <> 'REVOKED' OR revoked_at IS NOT NULL)
    )
);

CREATE UNIQUE INDEX uq_pending_invitation_email
    ON tenant_invitations (tenant_id, lower(invited_email))
    WHERE status = 'PENDING';
CREATE INDEX idx_invitations_tenant_status
    ON tenant_invitations (tenant_id, status, expires_at);

-- An assignment's scope must agree with its role. Facility-scoped roles also
-- require an existing facility membership for the target user.
CREATE FUNCTION medhub_validate_role_assignment() RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
    role_scope VARCHAR(20);
BEGIN
    SELECT scope INTO role_scope
      FROM tenant_roles
     WHERE tenant_id = NEW.tenant_id
       AND id = NEW.role_id
       AND is_active = TRUE;

    IF role_scope IS NULL THEN
        RAISE EXCEPTION 'Role is missing or inactive';
    END IF;

    IF role_scope = 'ORGANIZATION' AND NEW.facility_id IS NOT NULL THEN
        RAISE EXCEPTION 'Organization-scoped roles cannot target a facility';
    END IF;

    IF role_scope = 'FACILITY' THEN
        IF NEW.facility_id IS NULL THEN
            RAISE EXCEPTION 'Facility-scoped roles require a facility';
        END IF;

        IF NOT EXISTS (
            SELECT 1
              FROM facility_memberships fm
             WHERE fm.tenant_id = NEW.tenant_id
               AND fm.facility_id = NEW.facility_id
               AND fm.membership_id = NEW.membership_id
        ) THEN
            RAISE EXCEPTION 'User must be a member of the target facility';
        END IF;
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_validate_role_assignment
    BEFORE INSERT OR UPDATE OF tenant_id, membership_id, role_id, facility_id
    ON membership_role_assignments
    FOR EACH ROW EXECUTE FUNCTION medhub_validate_role_assignment();

-- RLS is mandatory for every tenant-owned authorization record.
ALTER TABLE tenant_roles ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_roles FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_roles_isolation ON tenant_roles
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE tenant_role_permissions ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_role_permissions FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_role_permissions_isolation ON tenant_role_permissions
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE membership_role_assignments ENABLE ROW LEVEL SECURITY;
ALTER TABLE membership_role_assignments FORCE ROW LEVEL SECURITY;
CREATE POLICY membership_role_assignments_isolation ON membership_role_assignments
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE tenant_invitations ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_invitations FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_invitations_isolation ON tenant_invitations
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);
