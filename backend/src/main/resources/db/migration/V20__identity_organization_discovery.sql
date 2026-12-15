-- Identity-scoped organization discovery supports multi-organization users
-- before a tenant context has been selected. The API passes the verified JWT
-- issuer + subject; the function returns only active memberships and safe labels.

GRANT SELECT (display_name, country_code, status)
    ON organizations TO medhub_control_plane;

CREATE FUNCTION medhub_list_identity_organizations(
    p_identity_issuer TEXT,
    p_identity_subject TEXT
)
RETURNS TABLE (
    organization_id UUID,
    display_name VARCHAR(160),
    country_code CHAR(2)
)
LANGUAGE SQL
STABLE
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT organization.id, organization.display_name, organization.country_code
      FROM public.app_users app_user
      JOIN public.tenant_memberships membership
        ON membership.user_id = app_user.id
      JOIN public.organizations organization
        ON organization.id = membership.tenant_id
     WHERE app_user.identity_issuer = p_identity_issuer
       AND app_user.identity_subject = p_identity_subject
       AND app_user.status = 'ACTIVE'
       AND membership.membership_status = 'ACTIVE'
       AND organization.status = 'ACTIVE'
     ORDER BY organization.display_name
     LIMIT 100
$$;

GRANT CREATE ON SCHEMA public TO medhub_control_plane;
ALTER FUNCTION medhub_list_identity_organizations(TEXT, TEXT) OWNER TO medhub_control_plane;
REVOKE CREATE ON SCHEMA public FROM medhub_control_plane;

REVOKE ALL ON FUNCTION medhub_list_identity_organizations(TEXT, TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION medhub_list_identity_organizations(TEXT, TEXT) TO medhub_app;

COMMENT ON FUNCTION medhub_list_identity_organizations(TEXT, TEXT)
IS 'Returns up to 100 active organizations for the exact OIDC issuer/subject supplied by the authenticated API. Exposes only organization ID, display name and country.';
