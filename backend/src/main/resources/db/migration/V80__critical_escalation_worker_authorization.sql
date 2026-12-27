-- Phase 3: allow the isolated escalation worker to re-check recipient authorization.
-- Only the columns needed to verify active facility membership and acknowledgement permission are exposed.
GRANT SELECT (tenant_id,membership_id,role_id,facility_id,revoked_at)
  ON public.membership_role_assignments TO medhub_worker;
GRANT SELECT (tenant_id,id,is_active,scope)
  ON public.tenant_roles TO medhub_worker;
GRANT SELECT (tenant_id,role_id,permission_key)
  ON public.tenant_role_permissions TO medhub_worker;
