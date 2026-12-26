-- Phase 1.6: isolate invitation background work from the public API role.
-- The control-plane function owner can bypass RLS, but has only column-level
-- SELECT on the two invitation tables and is a NOLOGIN role. The worker receives
-- only tenant IDs from the function and narrowly scoped table privileges for
-- invitation/outbox processing. It cannot access clinical or organization data.

GRANT SELECT (tenant_id, id, status, expires_at)
    ON tenant_invitations TO medhub_control_plane;
GRANT SELECT (tenant_id, invitation_id, status, next_attempt_at, lease_expires_at, created_at)
    ON invitation_delivery_outbox TO medhub_control_plane;

GRANT SELECT (tenant_id, id, status, expires_at)
    ON tenant_invitations TO medhub_worker;
GRANT UPDATE (status)
    ON tenant_invitations TO medhub_worker;

GRANT SELECT (
    id, tenant_id, invitation_id, recipient_email, payload_ciphertext,
    encryption_key_version, status, attempt_count, next_attempt_at,
    lease_owner, lease_expires_at, delivered_at, payload_erased_at,
    last_error_code, idempotency_key, created_at, max_attempts
) ON invitation_delivery_outbox TO medhub_worker;
GRANT UPDATE (
    status, attempt_count, next_attempt_at, lease_owner, lease_expires_at,
    delivered_at, payload_ciphertext, payload_erased_at, last_error_code, updated_at
) ON invitation_delivery_outbox TO medhub_worker;

CREATE FUNCTION medhub_list_invitation_work_tenants(p_limit INTEGER)
RETURNS TABLE (tenant_id UUID)
LANGUAGE plpgsql
VOLATILE
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    now_value TIMESTAMPTZ := clock_timestamp();
BEGIN
    IF p_limit IS NULL OR p_limit < 1 OR p_limit > 100 THEN
        RAISE EXCEPTION 'Tenant work batch limit must be between 1 and 100';
    END IF;

    RETURN QUERY
    SELECT invitation_work.tenant_id
      FROM (
          SELECT outbox.tenant_id, min(outbox.created_at) AS oldest_created_at
            FROM public.invitation_delivery_outbox outbox
            JOIN public.tenant_invitations invitation
              ON invitation.tenant_id = outbox.tenant_id
             AND invitation.id = outbox.invitation_id
           WHERE invitation.status = 'PENDING'
             AND (
                 invitation.expires_at <= now_value
                 OR (
                     invitation.expires_at > now_value
                     AND (
                         (outbox.status IN ('PENDING', 'RETRY')
                          AND outbox.next_attempt_at <= now_value)
                         OR
                         (outbox.status = 'PROCESSING'
                          AND outbox.lease_expires_at <= now_value)
                     )
                 )
             )
           GROUP BY outbox.tenant_id
           ORDER BY min(outbox.created_at)
           LIMIT p_limit
      ) invitation_work;
END;
$$;

-- Set grants and metadata while the migration role still owns the function.
REVOKE ALL ON FUNCTION medhub_list_invitation_work_tenants(INTEGER)
    FROM PUBLIC, medhub_app;
GRANT EXECUTE ON FUNCTION medhub_list_invitation_work_tenants(INTEGER)
    TO medhub_worker;

COMMENT ON FUNCTION medhub_list_invitation_work_tenants(INTEGER) IS
    'Returns only tenant UUIDs with due or expired invitation delivery work; executable only by medhub_worker.';

-- PostgreSQL requires the new owner to have CREATE on the containing schema
-- during ownership transfer. Grant it briefly, transfer, then revoke it.
GRANT CREATE ON SCHEMA public TO medhub_control_plane;
ALTER FUNCTION medhub_list_invitation_work_tenants(INTEGER)
    OWNER TO medhub_control_plane;
REVOKE CREATE ON SCHEMA public FROM medhub_control_plane;
