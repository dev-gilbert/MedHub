-- Phase 2: grant the patient-administration baseline to existing approved
-- tenant role templates. Clinical encounter permissions are deliberately not
-- included in either administrative template.
INSERT INTO tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT role.tenant_id, role.id, granted.permission_key
  FROM tenant_roles role
 CROSS JOIN unnest(ARRAY[
   'patient.read',
   'patient.register',
   'patient.identifier.manage',
   'patient.duplicate.review',
   'patient.access.manage',
   'patient.merge'
 ]::TEXT[]) AS granted(permission_key)
 WHERE role.role_key='ORGANIZATION_OWNER'
ON CONFLICT DO NOTHING;

INSERT INTO tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT role.tenant_id, role.id, granted.permission_key
  FROM tenant_roles role
 CROSS JOIN unnest(ARRAY[
   'patient.read',
   'patient.register',
   'patient.identifier.manage',
   'patient.duplicate.review'
 ]::TEXT[]) AS granted(permission_key)
 WHERE role.role_key='FACILITY_ADMIN'
ON CONFLICT DO NOTHING;
