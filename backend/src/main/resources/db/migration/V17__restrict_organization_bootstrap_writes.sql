-- The public API may read the selected organization but must provision it only
-- through the verified-identity SECURITY DEFINER onboarding capability.
REVOKE INSERT, UPDATE, DELETE ON organizations FROM medhub_app;
GRANT SELECT ON organizations TO medhub_app;
