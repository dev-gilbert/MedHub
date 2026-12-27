-- Tighten the onboarding function owner's app_users write capability.
-- V15 granted table-wide INSERT, although the onboarding function only needs
-- to create an identity record using these four columns. Keep the function's
-- required capability while preventing writes to status and other attributes.

REVOKE INSERT ON TABLE public.app_users FROM medhub_control_plane;

GRANT INSERT (identity_issuer, identity_subject, email, display_name)
    ON TABLE public.app_users TO medhub_control_plane;
