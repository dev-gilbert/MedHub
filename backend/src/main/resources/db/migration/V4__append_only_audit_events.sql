-- Audit history is append-only for the application runtime role.
CREATE FUNCTION medhub_reject_audit_mutation() RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'audit_events is append-only; % is not permitted', TG_OP;
END;
$$;

CREATE TRIGGER trg_audit_events_immutable
    BEFORE UPDATE OR DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION medhub_reject_audit_mutation();

-- The runtime role may append and read events subject to RLS, but cannot mutate
-- history or bypass row-level security. The migrator remains the table owner.
REVOKE UPDATE, DELETE, TRUNCATE ON audit_events FROM medhub_app;
GRANT SELECT, INSERT ON audit_events TO medhub_app;
