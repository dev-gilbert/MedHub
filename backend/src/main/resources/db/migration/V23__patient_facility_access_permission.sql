INSERT INTO permission_catalog(permission_key,description) VALUES
 ('patient.access.manage','Grant or revoke explicit patient access at a facility')
ON CONFLICT (permission_key) DO NOTHING;
