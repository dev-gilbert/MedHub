-- Phase 3: facility-governed critical laboratory result escalation.
-- Response windows and recipients must be configured and independently approved by the facility.
CREATE TABLE public.lab_critical_escalation_policies (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  response_window_minutes integer NOT NULL CHECK(response_window_minutes BETWEEN 1 AND 1440),
  repeat_interval_minutes integer NOT NULL CHECK(repeat_interval_minutes BETWEEN 1 AND 1440),
  max_levels integer NOT NULL CHECK(max_levels BETWEEN 1 AND 5),
  status text NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','APPROVED','RETIRED')),
  created_by uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  approved_by uuid REFERENCES public.app_users(id),
  approved_at timestamptz,
  approval_note text,
  UNIQUE(tenant_id,facility_id,id),
  CHECK((status='DRAFT' AND approved_by IS NULL AND approved_at IS NULL AND approval_note IS NULL)
     OR (status IN ('APPROVED','RETIRED') AND approved_by IS NOT NULL AND approved_at IS NOT NULL
         AND approval_note IS NOT NULL AND length(trim(approval_note))>0))
);
CREATE UNIQUE INDEX lab_one_approved_escalation_policy
  ON public.lab_critical_escalation_policies(tenant_id,facility_id) WHERE status='APPROVED';

CREATE TABLE public.lab_critical_escalation_recipients (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  policy_id uuid NOT NULL,
  escalation_level integer NOT NULL CHECK(escalation_level BETWEEN 1 AND 5),
  recipient_membership_id uuid NOT NULL,
  recipient_user_id uuid NOT NULL REFERENCES public.app_users(id),
  created_by uuid NOT NULL REFERENCES public.app_users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,policy_id,escalation_level,recipient_user_id),
  FOREIGN KEY(tenant_id,facility_id,policy_id)
    REFERENCES public.lab_critical_escalation_policies(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,recipient_membership_id)
    REFERENCES public.tenant_memberships(tenant_id,id),
  FOREIGN KEY(tenant_id,facility_id,recipient_membership_id)
    REFERENCES public.facility_memberships(tenant_id,facility_id,membership_id),
  CHECK(escalation_level>0)
);

CREATE TABLE public.lab_critical_escalation_events (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL,
  facility_id uuid NOT NULL,
  notification_id uuid NOT NULL,
  escalation_level integer NOT NULL CHECK(escalation_level BETWEEN 1 AND 5),
  event_type text NOT NULL CHECK(event_type IN ('NOTIFIED','EXHAUSTED')),
  recipient_user_id uuid REFERENCES public.app_users(id),
  status text NOT NULL CHECK(status IN ('PENDING','ACKNOWLEDGED','EXHAUSTED')),
  delivery_status text NOT NULL CHECK(delivery_status IN ('IN_APP_DELIVERED','NOT_APPLICABLE')),
  created_at timestamptz NOT NULL DEFAULT now(),
  delivered_at timestamptz,
  acknowledged_by uuid REFERENCES public.app_users(id),
  acknowledged_at timestamptz,
  acknowledgement_note text,
  UNIQUE(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,notification_id)
    REFERENCES public.lab_critical_notifications(tenant_id,facility_id,id),
  CHECK(
    (event_type='NOTIFIED' AND recipient_user_id IS NOT NULL AND delivery_status='IN_APP_DELIVERED'
      AND delivered_at IS NOT NULL AND status IN ('PENDING','ACKNOWLEDGED'))
    OR
    (event_type='EXHAUSTED' AND recipient_user_id IS NULL AND delivery_status='NOT_APPLICABLE'
      AND delivered_at IS NULL AND status='EXHAUSTED')
  ),
  CHECK(
    (status='ACKNOWLEDGED' AND acknowledged_by=recipient_user_id AND acknowledged_at IS NOT NULL
      AND acknowledgement_note IS NOT NULL AND length(trim(acknowledgement_note))>0)
    OR
    (status<>'ACKNOWLEDGED' AND acknowledged_by IS NULL AND acknowledged_at IS NULL AND acknowledgement_note IS NULL)
  )
);
CREATE UNIQUE INDEX lab_critical_escalation_once_per_recipient
  ON public.lab_critical_escalation_events(tenant_id,facility_id,notification_id,escalation_level,recipient_user_id)
  WHERE recipient_user_id IS NOT NULL;
CREATE UNIQUE INDEX lab_critical_escalation_once_exhausted
  ON public.lab_critical_escalation_events(tenant_id,facility_id,notification_id,escalation_level)
  WHERE event_type='EXHAUSTED';
CREATE INDEX lab_critical_escalation_inbox
  ON public.lab_critical_escalation_events(tenant_id,facility_id,recipient_user_id,created_at DESC)
  WHERE event_type='NOTIFIED';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['lab_critical_escalation_policies','lab_critical_escalation_recipients','lab_critical_escalation_events'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY',t);
    EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY',t);
    EXECUTE format(
      'CREATE POLICY %I ON public.%I USING(tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK(tenant_id=NULLIF(current_setting(''app.tenant_id'',true),'''')::uuid)',
      t||'_tenant_isolation',t);
  END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_critical_escalation_policy()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Critical-result escalation policies are retained' USING ERRCODE='42501'; END IF;
  IF TG_OP='INSERT' THEN
    IF NEW.status<>'DRAFT' THEN RAISE EXCEPTION 'New escalation policies must begin as drafts' USING ERRCODE='23514'; END IF;
    RETURN NEW;
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.response_window_minutes,NEW.repeat_interval_minutes,
         NEW.max_levels,NEW.created_by,NEW.created_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.response_window_minutes,OLD.repeat_interval_minutes,
         OLD.max_levels,OLD.created_by,OLD.created_at) THEN
    RAISE EXCEPTION 'Approved escalation policy terms are immutable' USING ERRCODE='42501';
  END IF;
  IF OLD.status='DRAFT' AND NEW.status='APPROVED' AND NEW.approved_by IS NOT NULL
     AND NEW.approved_by<>OLD.created_by AND NEW.approved_at IS NOT NULL
     AND NEW.approval_note IS NOT NULL AND length(trim(NEW.approval_note))>0 THEN RETURN NEW; END IF;
  IF OLD.status='APPROVED' AND NEW.status='RETIRED'
     AND NEW.approved_by=OLD.approved_by AND NEW.approved_at=OLD.approved_at
     AND NEW.approval_note=OLD.approval_note THEN RETURN NEW; END IF;
  RAISE EXCEPTION 'Invalid critical-result escalation policy transition' USING ERRCODE='23514';
END $$;
CREATE TRIGGER lab_critical_escalation_policy_guard
  BEFORE INSERT OR UPDATE OR DELETE ON public.lab_critical_escalation_policies
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_critical_escalation_policy();

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_critical_escalation_recipient()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE policy_status text; max_level integer; membership_user uuid;
BEGIN
  IF TG_OP<>'INSERT' THEN RAISE EXCEPTION 'Escalation recipients are immutable; create a new policy version' USING ERRCODE='42501'; END IF;
  SELECT status,max_levels INTO policy_status,max_level FROM public.lab_critical_escalation_policies
   WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.policy_id FOR SHARE;
  SELECT user_id INTO membership_user FROM public.tenant_memberships
   WHERE tenant_id=NEW.tenant_id AND id=NEW.recipient_membership_id AND membership_status='ACTIVE';
  IF policy_status<>'DRAFT' OR NEW.escalation_level>max_level OR membership_user IS DISTINCT FROM NEW.recipient_user_id THEN
    RAISE EXCEPTION 'Recipient must be an active facility member on a draft escalation policy' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER lab_critical_escalation_recipient_guard
  BEFORE INSERT OR UPDATE OR DELETE ON public.lab_critical_escalation_recipients
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_critical_escalation_recipient();

CREATE OR REPLACE FUNCTION public.medhub_guard_lab_critical_escalation_event()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Critical-result escalation history is retained' USING ERRCODE='42501'; END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.notification_id,NEW.escalation_level,NEW.event_type,
         NEW.recipient_user_id,NEW.delivery_status,NEW.created_at,NEW.delivered_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.notification_id,OLD.escalation_level,OLD.event_type,
         OLD.recipient_user_id,OLD.delivery_status,OLD.created_at,OLD.delivered_at) THEN
    RAISE EXCEPTION 'Escalation event provenance is immutable' USING ERRCODE='42501';
  END IF;
  IF OLD.status='PENDING' AND NEW.status='ACKNOWLEDGED'
     AND NEW.acknowledged_by=OLD.recipient_user_id AND NEW.acknowledged_at IS NOT NULL
     AND NEW.acknowledgement_note IS NOT NULL AND length(trim(NEW.acknowledgement_note))>0 THEN RETURN NEW; END IF;
  RAISE EXCEPTION 'Invalid critical-result escalation event transition' USING ERRCODE='23514';
END $$;
CREATE TRIGGER lab_critical_escalation_event_guard
  BEFORE UPDATE OR DELETE ON public.lab_critical_escalation_events
  FOR EACH ROW EXECUTE FUNCTION public.medhub_guard_lab_critical_escalation_event();

INSERT INTO public.permission_catalog(permission_key,description)
VALUES ('lab.critical.escalation.manage','Configure and approve facility critical-result escalation policy')
ON CONFLICT DO NOTHING;
INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'lab.critical.escalation.manage' FROM public.tenant_roles WHERE role_key='ORGANIZATION_OWNER'
ON CONFLICT DO NOTHING;

-- Worker can see only the columns needed to find due tenant IDs and append escalation events.
GRANT SELECT (tenant_id,facility_id,id,status,created_at)
  ON public.lab_critical_notifications TO medhub_control_plane;
GRANT SELECT (tenant_id,facility_id,id,response_window_minutes,repeat_interval_minutes,max_levels,status)
  ON public.lab_critical_escalation_policies TO medhub_control_plane;
GRANT SELECT (tenant_id,facility_id,policy_id,escalation_level,recipient_user_id)
  ON public.lab_critical_escalation_recipients TO medhub_control_plane;
GRANT SELECT (tenant_id,facility_id,notification_id,escalation_level,status,event_type,created_at)
  ON public.lab_critical_escalation_events TO medhub_control_plane;

GRANT SELECT (tenant_id,facility_id,id,status,created_at)
  ON public.lab_critical_notifications TO medhub_worker;
GRANT SELECT (tenant_id,facility_id,id,response_window_minutes,repeat_interval_minutes,max_levels,status)
  ON public.lab_critical_escalation_policies TO medhub_worker;
GRANT SELECT (tenant_id,facility_id,policy_id,escalation_level,recipient_user_id)
  ON public.lab_critical_escalation_recipients TO medhub_worker;
GRANT SELECT (tenant_id,facility_id,notification_id,escalation_level,status,event_type,created_at)
  ON public.lab_critical_escalation_events TO medhub_worker;
GRANT INSERT ON public.lab_critical_escalation_events TO medhub_worker;
GRANT SELECT (tenant_id,id,user_id,membership_status)
  ON public.tenant_memberships TO medhub_worker;
GRANT SELECT (tenant_id,facility_id,membership_id)
  ON public.facility_memberships TO medhub_worker;
GRANT SELECT (id,status)
  ON public.app_users TO medhub_worker;

CREATE FUNCTION public.medhub_list_lab_critical_work_tenants(p_limit integer)
RETURNS TABLE(tenant_id uuid)
LANGUAGE plpgsql VOLATILE SECURITY DEFINER
SET search_path=pg_catalog,pg_temp
AS $$
BEGIN
  IF p_limit IS NULL OR p_limit<1 OR p_limit>100 THEN
    RAISE EXCEPTION 'Tenant work batch limit must be between 1 and 100';
  END IF;
  RETURN QUERY
  SELECT due.tenant_id FROM (
    SELECT n.tenant_id,min(n.created_at) AS oldest
    FROM public.lab_critical_notifications n
    JOIN public.lab_critical_escalation_policies p
      ON p.tenant_id=n.tenant_id AND p.facility_id=n.facility_id AND p.status='APPROVED'
    LEFT JOIN public.lab_critical_escalation_events e
      ON e.tenant_id=n.tenant_id AND e.facility_id=n.facility_id AND e.notification_id=n.id
    WHERE n.status='PENDING'
      AND NOT EXISTS (
        SELECT 1 FROM public.lab_critical_escalation_events ack
        WHERE ack.tenant_id=n.tenant_id AND ack.facility_id=n.facility_id
          AND ack.notification_id=n.id AND ack.status IN ('ACKNOWLEDGED','EXHAUSTED'))
      AND (
        (e.notification_id IS NULL AND n.created_at+p.response_window_minutes*interval '1 minute'<=now())
        OR
        (e.notification_id IS NOT NULL AND e.created_at+p.repeat_interval_minutes*interval '1 minute'<=now()
          AND e.escalation_level<=p.max_levels
          AND e.escalation_level=(SELECT max(e2.escalation_level) FROM public.lab_critical_escalation_events e2
            WHERE e2.tenant_id=n.tenant_id AND e2.facility_id=n.facility_id AND e2.notification_id=n.id))
      )
    GROUP BY n.tenant_id ORDER BY min(n.created_at) LIMIT p_limit
  ) due;
END $$;
REVOKE ALL ON FUNCTION public.medhub_list_lab_critical_work_tenants(integer) FROM PUBLIC,medhub_app;
GRANT EXECUTE ON FUNCTION public.medhub_list_lab_critical_work_tenants(integer) TO medhub_worker;
GRANT CREATE ON SCHEMA public TO medhub_control_plane;
ALTER FUNCTION public.medhub_list_lab_critical_work_tenants(integer) OWNER TO medhub_control_plane;
REVOKE CREATE ON SCHEMA public FROM medhub_control_plane;
