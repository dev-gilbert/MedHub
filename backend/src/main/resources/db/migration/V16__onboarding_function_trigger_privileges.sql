-- Phase 1.9 follow-up: privileges required by the bootstrap assignment trigger and identity upsert.
GRANT SELECT (display_name) ON app_users TO medhub_control_plane;
GRANT SELECT (tenant_id, id, scope, is_active) ON tenant_roles TO medhub_control_plane;
GRANT SELECT (tenant_id, facility_id, membership_id)
    ON facility_memberships TO medhub_control_plane;
