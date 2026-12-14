-- Phase 1.3: distributed, privacy-preserving invitation acceptance rate limits.
-- The runtime role can consume a rate-limit decision but cannot inspect or edit buckets.

CREATE TABLE medhub_invitation_rate_limits (
    bucket_key VARCHAR(72) PRIMARY KEY,
    window_started_at TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL CHECK (attempts > 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_invitation_rate_limit_window
    ON medhub_invitation_rate_limits (window_started_at);

REVOKE ALL ON TABLE medhub_invitation_rate_limits FROM PUBLIC, medhub_app;

CREATE FUNCTION medhub_consume_invitation_rate_limit(
    p_ip_fingerprint TEXT,
    p_token_fingerprint TEXT,
    p_window_seconds INTEGER,
    p_ip_limit INTEGER,
    p_token_limit INTEGER
) RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, public
AS $$
DECLARE
    ip_attempts INTEGER;
    token_attempts INTEGER;
    window_interval INTERVAL;
    current_time_value TIMESTAMPTZ := clock_timestamp();
BEGIN
    IF p_ip_fingerprint IS NULL OR length(p_ip_fingerprint) <> 64
       OR p_token_fingerprint IS NULL OR length(p_token_fingerprint) <> 64
       OR p_window_seconds < 1 OR p_window_seconds > 86400
       OR p_ip_limit < 1 OR p_token_limit < 1 THEN
        RAISE EXCEPTION 'Invalid invitation rate-limit arguments';
    END IF;

    window_interval := make_interval(secs => p_window_seconds);

    INSERT INTO public.medhub_invitation_rate_limits AS current_bucket
        (bucket_key, window_started_at, attempts, updated_at)
    VALUES ('ip:' || p_ip_fingerprint, current_time_value, 1, current_time_value)
    ON CONFLICT (bucket_key) DO UPDATE
       SET window_started_at = CASE
               WHEN current_bucket.window_started_at <= current_time_value - window_interval
               THEN current_time_value
               ELSE current_bucket.window_started_at
           END,
           attempts = CASE
               WHEN current_bucket.window_started_at <= current_time_value - window_interval
               THEN 1
               ELSE current_bucket.attempts + 1
           END,
           updated_at = current_time_value
    RETURNING attempts INTO ip_attempts;

    INSERT INTO public.medhub_invitation_rate_limits AS current_bucket
        (bucket_key, window_started_at, attempts, updated_at)
    VALUES ('token:' || p_token_fingerprint, current_time_value, 1, current_time_value)
    ON CONFLICT (bucket_key) DO UPDATE
       SET window_started_at = CASE
               WHEN current_bucket.window_started_at <= current_time_value - window_interval
               THEN current_time_value
               ELSE current_bucket.window_started_at
           END,
           attempts = CASE
               WHEN current_bucket.window_started_at <= current_time_value - window_interval
               THEN 1
               ELSE current_bucket.attempts + 1
           END,
           updated_at = current_time_value
    RETURNING attempts INTO token_attempts;

    -- Bound table growth by removing fingerprints that have been inactive for
    -- at least 24 hours. The indexed timestamp keeps cleanup bounded.
    DELETE FROM public.medhub_invitation_rate_limits
     WHERE window_started_at < current_time_value - INTERVAL '24 hours';

    RETURN ip_attempts <= p_ip_limit AND token_attempts <= p_token_limit;
END;
$$;

REVOKE ALL ON FUNCTION medhub_consume_invitation_rate_limit(TEXT, TEXT, INTEGER, INTEGER, INTEGER)
    FROM PUBLIC;
GRANT EXECUTE ON FUNCTION medhub_consume_invitation_rate_limit(TEXT, TEXT, INTEGER, INTEGER, INTEGER)
    TO medhub_app;
