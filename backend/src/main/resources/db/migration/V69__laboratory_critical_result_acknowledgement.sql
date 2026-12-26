-- Phase 3 laboratory: critical-result notification and recipient acknowledgement.
-- Criticality is explicitly designated by laboratory staff; numeric thresholds remain governed
-- by the facility's approved clinical policy and are not inferred by this schema.
ALTER TABLE public.lab_drafts
  ADD COLUMN critical_flag BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN critical_reason TEXT;
ALTER TABLE public.lab_results
  ADD COLUMN critical_flag BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN critical_reason TEXT,
  ADD CONSTRAINT uq_lab_result_tenant_facility_id UNIQUE(tenant_id,facility_id,id);

ALTER TABLE public.lab_drafts
  ADD CONSTRAINT ck_lab_draft_critical_reason
  CHECK((critical_flag AND critical_reason IS NOT NULL AND length(trim(critical_reason))>0)
     OR (NOT critical_flag AND critical_reason IS NULL));
ALTER TABLE public.lab_results
  ADD CONSTRAINT ck_lab_result_critical_reason
  CHECK((critical_flag AND critical_reason IS NOT NULL AND length(trim(critical_reason))>0)
     OR (NOT critical_flag AND critical_reason IS NULL));

CREATE TABLE public.lab_critical_notifications (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  facility_id UUID NOT NULL,
  case_id UUID NOT NULL,
  result_id UUID NOT NULL,
  recipient_user_id UUID NOT NULL REFERENCES public.app_users(id),
  status TEXT NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','ACKNOWLEDGED')),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  acknowledged_by UUID REFERENCES public.app_users(id),
  acknowledged_at TIMESTAMPTZ,
  acknowledgement_note TEXT,
  UNIQUE(tenant_id,facility_id,id),
  UNIQUE(tenant_id,facility_id,result_id),
  FOREIGN KEY(tenant_id,facility_id,case_id)
    REFERENCES public.lab_cases(tenant_id,facility_id,id),
  FOREIGN KEY(tenant_id,facility_id,result_id)
    REFERENCES public.lab_results(tenant_id,facility_id,id),
  CHECK(
    (status='PENDING' AND acknowledged_by IS NULL AND acknowledged_at IS NULL AND acknowledgement_note IS NULL)
    OR
    (status='ACKNOWLEDGED' AND acknowledged_by=recipient_user_id AND acknowledged_at IS NOT NULL
      AND acknowledgement_note IS NOT NULL AND length(trim(acknowledgement_note))>0)
  )
);

ALTER TABLE public.lab_critical_notifications ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.lab_critical_notifications FORCE ROW LEVEL SECURITY;
CREATE POLICY lab_critical_notifications_tenant_isolation
  ON public.lab_critical_notifications
  USING(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid)
  WITH CHECK(tenant_id=NULLIF(current_setting('app.tenant_id',true),'')::uuid);

CREATE INDEX lab_critical_notifications_recipient_queue
  ON public.lab_critical_notifications(tenant_id,facility_id,recipient_user_id,status,created_at);

CREATE OR REPLACE FUNCTION public.lab_critical_notification_transition()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN
    RAISE EXCEPTION 'Critical-result notification history is retained' USING ERRCODE='42501';
  END IF;
  IF ROW(NEW.tenant_id,NEW.facility_id,NEW.case_id,NEW.result_id,NEW.recipient_user_id,NEW.created_at)
     IS DISTINCT FROM
     ROW(OLD.tenant_id,OLD.facility_id,OLD.case_id,OLD.result_id,OLD.recipient_user_id,OLD.created_at) THEN
    RAISE EXCEPTION 'Critical-result notification provenance is immutable' USING ERRCODE='42501';
  END IF;
  IF OLD.status='PENDING' AND NEW.status='ACKNOWLEDGED'
     AND NEW.acknowledged_by=OLD.recipient_user_id
     AND NEW.acknowledged_at IS NOT NULL
     AND NEW.acknowledgement_note IS NOT NULL
     AND length(trim(NEW.acknowledgement_note))>0 THEN
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'Invalid critical-result notification transition' USING ERRCODE='23514';
END $$;

CREATE TRIGGER lab_critical_notification_guard
  BEFORE UPDATE OR DELETE ON public.lab_critical_notifications
  FOR EACH ROW EXECUTE FUNCTION public.lab_critical_notification_transition();

INSERT INTO public.permission_catalog(permission_key,description)
VALUES('lab.critical.acknowledge','Acknowledge critical laboratory results assigned to the authenticated clinician')
ON CONFLICT DO NOTHING;

INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
SELECT tenant_id,id,'lab.critical.acknowledge'
FROM public.tenant_roles WHERE role_key='CLINICIAN'
ON CONFLICT DO NOTHING;
