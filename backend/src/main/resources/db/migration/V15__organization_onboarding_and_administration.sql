-- Phase 1.9: trusted organization onboarding and facility configuration.
-- The onboarding API uses a narrowly scoped database capability owned by a
-- non-login role. The public API must not expose generic organization writes.

ALTER TABLE organizations
    ADD COLUMN registration_number VARCHAR(100),
    ADD COLUMN tax_identification_number VARCHAR(100),
    ADD COLUMN contact_email VARCHAR(320),
    ADD COLUMN contact_phone VARCHAR(40);

ALTER TABLE facilities
    ADD COLUMN address_line VARCHAR(240),
    ADD COLUMN district VARCHAR(120),
    ADD COLUMN province VARCHAR(120),
    ADD COLUMN phone VARCHAR(40),
    ADD COLUMN email VARCHAR(320);

CREATE TABLE departments (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    code VARCHAR(40) NOT NULL,
    name VARCHAR(160) NOT NULL,
    department_type VARCHAR(24) NOT NULL
        CHECK (department_type IN ('CLINICAL', 'DIAGNOSTIC', 'ADMINISTRATIVE', 'SUPPORT', 'OTHER')),
    status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE', 'INACTIVE')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, facility_id, id),
    UNIQUE (tenant_id, facility_id, code),
    FOREIGN KEY (tenant_id, facility_id) REFERENCES facilities (tenant_id, id)
);

CREATE TABLE service_points (
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    department_id UUID NOT NULL,
    code VARCHAR(40) NOT NULL,
    name VARCHAR(160) NOT NULL,
    service_point_type VARCHAR(24) NOT NULL
        CHECK (service_point_type IN ('RECEPTION', 'TRIAGE', 'CONSULTATION', 'LABORATORY', 'IMAGING', 'PHARMACY', 'CASHIER', 'OTHER')),
    status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE', 'INACTIVE')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, department_id, code),
    FOREIGN KEY (tenant_id, facility_id, department_id)
        REFERENCES departments (tenant_id, facility_id, id)
);

CREATE INDEX idx_departments_facility_status
    ON departments (tenant_id, facility_id, status);
CREATE INDEX idx_service_points_department_status
    ON service_points (tenant_id, department_id, status);

ALTER TABLE departments ENABLE ROW LEVEL SECURITY;
ALTER TABLE departments FORCE ROW LEVEL SECURITY;
CREATE POLICY departments_tenant_isolation ON departments
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE service_points ENABLE ROW LEVEL SECURITY;
ALTER TABLE service_points FORCE ROW LEVEL SECURITY;
CREATE POLICY service_points_tenant_isolation ON service_points
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

INSERT INTO permission_catalog (permission_key, description) VALUES
    ('department.read', 'View departments within authorized facilities'),
    ('department.manage', 'Create and manage departments within authorized facilities'),
    ('service_point.read', 'View service points within authorized facilities'),
    ('service_point.manage', 'Create and manage service points within authorized facilities')
ON CONFLICT (permission_key) DO NOTHING;

-- The non-login function owner receives only the columns needed by this one
-- bootstrap function. It remains unable to log in and cannot be assumed by app.
GRANT INSERT (legal_name, display_name, country_code, status,
              registration_number, tax_identification_number, contact_email, contact_phone)
    ON organizations TO medhub_control_plane;
GRANT SELECT (id) ON organizations TO medhub_control_plane;

GRANT INSERT (tenant_id, code, name, facility_type, status, address_line, district, province, phone, email)
    ON facilities TO medhub_control_plane;
GRANT SELECT (id) ON facilities TO medhub_control_plane;

GRANT INSERT (identity_issuer, identity_subject, email, display_name)
    ON app_users TO medhub_control_plane;
GRANT SELECT (id, identity_issuer, identity_subject, status)
    ON app_users TO medhub_control_plane;
GRANT UPDATE (email, display_name, updated_at)
    ON app_users TO medhub_control_plane;

GRANT INSERT (tenant_id, user_id, membership_status)
    ON tenant_memberships TO medhub_control_plane;
GRANT SELECT (id, tenant_id, user_id, membership_status)
    ON tenant_memberships TO medhub_control_plane;

GRANT INSERT (tenant_id, facility_id, membership_id)
    ON facility_memberships TO medhub_control_plane;

GRANT INSERT (tenant_id, role_key, display_name, description, scope, is_system_template, is_active)
    ON tenant_roles TO medhub_control_plane;
GRANT SELECT (id, tenant_id, role_key) ON tenant_roles TO medhub_control_plane;
GRANT INSERT (tenant_id, role_id, permission_key)
    ON tenant_role_permissions TO medhub_control_plane;
GRANT INSERT (tenant_id, membership_id, role_id, facility_id)
    ON membership_role_assignments TO medhub_control_plane;

GRANT INSERT (tenant_id, actor_user_id, action, resource_type, resource_id,
              outcome, reason_code, metadata)
    ON audit_events TO medhub_control_plane;
GRANT INSERT (tenant_id, facility_id, code, name, department_type, status)
    ON departments TO medhub_control_plane;
GRANT SELECT (id) ON departments TO medhub_control_plane;
GRANT INSERT (tenant_id, facility_id, department_id, code, name, service_point_type, status)
    ON service_points TO medhub_control_plane;
GRANT SELECT (id) ON service_points TO medhub_control_plane;

CREATE FUNCTION medhub_onboard_organization(
    p_legal_name TEXT,
    p_display_name TEXT,
    p_country_code TEXT,
    p_registration_number TEXT,
    p_tax_identification_number TEXT,
    p_contact_email TEXT,
    p_contact_phone TEXT,
    p_facility_code TEXT,
    p_facility_name TEXT,
    p_facility_type TEXT,
    p_facility_address TEXT,
    p_facility_district TEXT,
    p_facility_province TEXT,
    p_facility_phone TEXT,
    p_facility_email TEXT,
    p_identity_issuer TEXT,
    p_identity_subject TEXT,
    p_identity_email TEXT,
    p_identity_display_name TEXT
)
RETURNS TABLE (
    organization_id UUID,
    facility_id UUID,
    department_id UUID,
    service_point_id UUID,
    membership_id UUID,
    owner_role_id UUID,
    facility_admin_role_id UUID
)
LANGUAGE plpgsql
VOLATILE
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    new_organization_id UUID;
    new_facility_id UUID;
    new_department_id UUID;
    new_service_point_id UUID;
    new_user_id UUID;
    new_membership_id UUID;
    new_owner_role_id UUID;
    new_facility_admin_role_id UUID;
BEGIN
    IF p_legal_name IS NULL OR length(btrim(p_legal_name)) NOT BETWEEN 2 AND 200
       OR p_display_name IS NULL OR length(btrim(p_display_name)) NOT BETWEEN 2 AND 160
       OR p_country_code IS NULL OR p_country_code !~ '^[A-Z]{2}$'
       OR p_facility_code IS NULL OR length(btrim(p_facility_code)) NOT BETWEEN 2 AND 40
       OR p_facility_name IS NULL OR length(btrim(p_facility_name)) NOT BETWEEN 2 AND 180
       OR p_facility_type NOT IN ('HOSPITAL', 'CLINIC', 'HEALTH_CENTRE', 'DISPENSARY', 'OTHER')
       OR p_identity_issuer IS NULL OR length(btrim(p_identity_issuer)) NOT BETWEEN 8 AND 500
       OR p_identity_subject IS NULL OR length(btrim(p_identity_subject)) NOT BETWEEN 1 AND 255
       OR p_identity_email IS NULL OR length(btrim(p_identity_email)) NOT BETWEEN 3 AND 320
       OR position('@' IN p_identity_email) < 2
    THEN
        RAISE EXCEPTION 'Invalid organization onboarding input' USING ERRCODE = '22023';
    END IF;

    INSERT INTO public.organizations (
        legal_name, display_name, country_code, status,
        registration_number, tax_identification_number, contact_email, contact_phone
    ) VALUES (
        btrim(p_legal_name), btrim(p_display_name), p_country_code, 'ACTIVE',
        nullif(btrim(p_registration_number), ''), nullif(btrim(p_tax_identification_number), ''),
        nullif(lower(btrim(p_contact_email)), ''), nullif(btrim(p_contact_phone), '')
    ) RETURNING id INTO new_organization_id;

    INSERT INTO public.facilities (
        tenant_id, code, name, facility_type, status,
        address_line, district, province, phone, email
    ) VALUES (
        new_organization_id, upper(btrim(p_facility_code)), btrim(p_facility_name),
        p_facility_type, 'ACTIVE', nullif(btrim(p_facility_address), ''),
        nullif(btrim(p_facility_district), ''), nullif(btrim(p_facility_province), ''),
        nullif(btrim(p_facility_phone), ''), nullif(lower(btrim(p_facility_email)), '')
    ) RETURNING id INTO new_facility_id;

    INSERT INTO public.app_users (identity_issuer, identity_subject, email, display_name)
    VALUES (btrim(p_identity_issuer), btrim(p_identity_subject),
            lower(btrim(p_identity_email)), nullif(btrim(p_identity_display_name), ''))
    ON CONFLICT (identity_issuer, identity_subject)
    DO UPDATE SET email = EXCLUDED.email,
                  display_name = coalesce(EXCLUDED.display_name, public.app_users.display_name),
                  updated_at = now()
      WHERE public.app_users.status = 'ACTIVE'
    RETURNING id INTO new_user_id;

    IF new_user_id IS NULL THEN
        RAISE EXCEPTION 'Authenticated account is not eligible for organization onboarding'
            USING ERRCODE = '42501';
    END IF;

    INSERT INTO public.tenant_memberships (tenant_id, user_id, membership_status)
    VALUES (new_organization_id, new_user_id, 'ACTIVE')
    RETURNING id INTO new_membership_id;

    INSERT INTO public.facility_memberships (tenant_id, facility_id, membership_id)
    VALUES (new_organization_id, new_facility_id, new_membership_id);

    INSERT INTO public.tenant_roles (
        tenant_id, role_key, display_name, description, scope, is_system_template, is_active
    ) VALUES (
        new_organization_id, 'ORGANIZATION_OWNER', 'Organization Owner',
        'Initial organization administrator with full organization configuration authority.',
        'ORGANIZATION', TRUE, TRUE
    ) RETURNING id INTO new_owner_role_id;

    INSERT INTO public.tenant_role_permissions (tenant_id, role_id, permission_key)
    SELECT new_organization_id, new_owner_role_id, permission_key
      FROM unnest(ARRAY[
        'organization.read', 'organization.manage',
        'facility.read', 'facility.manage',
        'membership.read', 'membership.invite', 'membership.manage',
        'role.read', 'role.manage', 'audit.read',
        'department.read', 'department.manage',
        'service_point.read', 'service_point.manage'
      ]::TEXT[]) AS granted(permission_key);

    INSERT INTO public.tenant_roles (
        tenant_id, role_key, display_name, description, scope, is_system_template, is_active
    ) VALUES (
        new_organization_id, 'FACILITY_ADMIN', 'Facility Administrator',
        'Manages the assigned facility departments, service points and facility team.',
        'FACILITY', TRUE, TRUE
    ) RETURNING id INTO new_facility_admin_role_id;

    INSERT INTO public.tenant_role_permissions (tenant_id, role_id, permission_key)
    SELECT new_organization_id, new_facility_admin_role_id, permission_key
      FROM unnest(ARRAY[
        'facility.read', 'facility.manage',
        'membership.read', 'membership.invite',
        'role.read', 'role.manage',
        'department.read', 'department.manage',
        'service_point.read', 'service_point.manage'
      ]::TEXT[]) AS granted(permission_key);

    INSERT INTO public.membership_role_assignments (
        tenant_id, membership_id, role_id, facility_id
    ) VALUES (new_organization_id, new_membership_id, new_owner_role_id, NULL);

    INSERT INTO public.departments (
        tenant_id, facility_id, code, name, department_type, status
    ) VALUES (
        new_organization_id, new_facility_id, 'GENERAL', 'General Services', 'CLINICAL', 'ACTIVE'
    ) RETURNING id INTO new_department_id;

    INSERT INTO public.service_points (
        tenant_id, facility_id, department_id, code, name, service_point_type, status
    ) VALUES (
        new_organization_id, new_facility_id, new_department_id,
        'RECEPTION', 'Reception', 'RECEPTION', 'ACTIVE'
    ) RETURNING id INTO new_service_point_id;

    INSERT INTO public.audit_events (
        tenant_id, actor_user_id, action, resource_type, resource_id,
        outcome, reason_code, metadata
    ) VALUES (
        new_organization_id, new_user_id, 'organization.onboarded',
        'organization', new_organization_id::TEXT, 'SUCCESS',
        'SELF_SERVICE_VERIFIED_IDENTITY',
        pg_catalog.jsonb_build_object(
            'facility_id', new_facility_id,
            'owner_role_id', new_owner_role_id,
            'country_code', p_country_code
        )
    );

    RETURN QUERY SELECT new_organization_id, new_facility_id, new_department_id,
        new_service_point_id, new_membership_id, new_owner_role_id, new_facility_admin_role_id;
END;
$$;

REVOKE ALL ON FUNCTION medhub_onboard_organization(
    TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT,
    TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT
) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION medhub_onboard_organization(
    TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT,
    TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT
) TO medhub_app;

COMMENT ON FUNCTION medhub_onboard_organization(
    TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT,
    TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT
) IS 'Creates one organization, its first facility, bootstrap departments/service point and verified OIDC organization owner.';

GRANT CREATE ON SCHEMA public TO medhub_control_plane;
ALTER FUNCTION medhub_onboard_organization(
    TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT,
    TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT, TEXT
) OWNER TO medhub_control_plane;
REVOKE CREATE ON SCHEMA public FROM medhub_control_plane;
