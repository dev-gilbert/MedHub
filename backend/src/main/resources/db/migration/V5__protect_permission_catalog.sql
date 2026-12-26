-- Permission definitions are application-owned metadata, not tenant-editable data.
-- The runtime API may read the catalog but must not create or alter permission keys.
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON permission_catalog FROM medhub_app;
GRANT SELECT ON permission_catalog TO medhub_app;
