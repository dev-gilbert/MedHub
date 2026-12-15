-- Operational outpatient role templates and explicit authority to assign them.
-- System roles are assignable by scoped template-appointment permissions rather
-- than requiring the inviter to personally hold every clinical/financial power.

INSERT INTO public.permission_catalog(permission_key,description) VALUES
 ('role.assign.operational_templates','Assign approved receptionist and cashier role templates'),
 ('role.assign.clinical_templates','Appoint approved triage and clinician role templates'),
 ('role.assign.governance','Appoint facility administrators and clinical governance leads'),
 ('catalog.read','View the facility service catalog'),
 ('catalog.manage','Create and maintain facility services and tariffs'),
 ('billing.policy.manage','Configure facility billing and prepaid/postpaid policy'),
 ('queue.manage','Manage facility queue ticket transitions'),
 ('triage.record','Record clinician-assigned triage observations'),
 ('triage.read','Read triage observations'),
 ('triage.handoff.acknowledge','Acknowledge an assigned triage handoff'),
 ('followup.manage','Create and manage patient follow-up tasks'),
 ('payment.reverse','Reverse or refund eligible patient payments'),
 ('followup.manage','Create and manage patient follow-up tasks')
ON CONFLICT(permission_key) DO NOTHING;

CREATE FUNCTION public.medhub_seed_outpatient_role_templates() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.role_key='ORGANIZATION_OWNER' THEN
    INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
    VALUES
      (NEW.tenant_id,'RECEPTIONIST','Receptionist','Registers patients and manages appointments and reception queues.','FACILITY',TRUE,TRUE),
      (NEW.tenant_id,'TRIAGE_NURSE','Triage Nurse','Records observations and manages governed triage escalation/handoff.','FACILITY',TRUE,TRUE),
      (NEW.tenant_id,'CLINICIAN','Clinician','Owns outpatient encounters, clinical notes, diagnoses and orders.','FACILITY',TRUE,TRUE),
      (NEW.tenant_id,'CASHIER','Cashier / Billing Officer','Issues invoices, records manual payments and reconciles receipts.','FACILITY',TRUE,TRUE)
    ON CONFLICT(tenant_id,role_key) DO NOTHING;

    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key
      FROM unnest(ARRAY[
        'role.assign.operational_templates','role.assign.clinical_templates','role.assign.governance',
        'catalog.read','catalog.manage','schedule.manage','billing.policy.manage',
        'appointment.read','appointment.manage','queue.manage','report.read'
      ]::TEXT[]) p(permission_key)
    ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='FACILITY_ADMIN' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key
      FROM unnest(ARRAY[
        'role.assign.operational_templates','catalog.read','catalog.manage','schedule.manage',
        'billing.policy.manage','appointment.read','patient.read','patient.access.manage','patient.duplicate.review','report.read','billing.read'
      ]::TEXT[]) p(permission_key)
    ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='RECEPTIONIST' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key
      FROM unnest(ARRAY[
        'patient.read','patient.register','patient.identifier.manage','patient.duplicate.review',
        'appointment.read','appointment.manage','queue.manage','schedule.manage','catalog.read'
      ]::TEXT[]) p(permission_key)
    ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='TRIAGE_NURSE' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key
      FROM unnest(ARRAY[
        'patient.read','appointment.read','triage.read','triage.record','triage.escalate',
        'triage.handoff.acknowledge','triage.protocol.read'
      ]::TEXT[]) p(permission_key)
    ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='CLINICIAN' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key
      FROM unnest(ARRAY[
        'patient.read','appointment.read','triage.read','triage.record','triage.escalate',
        'triage.handoff.acknowledge','triage.protocol.read',
        'encounter.read','encounter.create','encounter.document','encounter.sign','encounter.amend',
        'encounter.start','encounter.close','encounter.cancel',
        'order.read','order.create','order.cancel','order.authorize','order.schedule','order.start',
        'order.complete','order.reject','catalog.read','followup.manage'
      ]::TEXT[]) p(permission_key)
    ON CONFLICT DO NOTHING;
  ELSIF NEW.role_key='CASHIER' THEN
    INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
    SELECT NEW.tenant_id,NEW.id,p.permission_key
      FROM unnest(ARRAY[
        'patient.read','billing.read','billing.manage','payment.collect','payment.reverse',
        'invoice.reconcile','report.read'
      ]::TEXT[]) p(permission_key)
    ON CONFLICT DO NOTHING;
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_seed_outpatient_role_templates
AFTER INSERT ON public.tenant_roles
FOR EACH ROW EXECUTE FUNCTION public.medhub_seed_outpatient_role_templates();

-- Seed role templates for organizations already onboarded before this migration.
INSERT INTO public.tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
SELECT DISTINCT r.tenant_id,t.role_key,t.display_name,t.description,'FACILITY',TRUE,TRUE
  FROM public.tenant_roles r
 CROSS JOIN (VALUES
   ('RECEPTIONIST','Receptionist','Registers patients and manages appointments and reception queues.'),
   ('TRIAGE_NURSE','Triage Nurse','Records observations and manages governed triage escalation/handoff.'),
   ('CLINICIAN','Clinician','Owns outpatient encounters, clinical notes, diagnoses and orders.'),
   ('CASHIER','Cashier / Billing Officer','Issues invoices, records manual payments and reconciles receipts.')
 ) AS t(role_key,display_name,description)
 WHERE r.role_key='ORGANIZATION_OWNER'
ON CONFLICT(tenant_id,role_key) DO NOTHING;

-- Re-run the trigger's permission seeding explicitly for existing role rows.
DO $$
DECLARE r RECORD;
BEGIN
  FOR r IN SELECT id,tenant_id,role_key FROM public.tenant_roles
    WHERE role_key IN ('ORGANIZATION_OWNER','FACILITY_ADMIN','RECEPTIONIST','TRIAGE_NURSE','CLINICIAN','CASHIER')
  LOOP
    IF r.role_key='ORGANIZATION_OWNER' THEN
      INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
      SELECT r.tenant_id,r.id,p.permission_key FROM unnest(ARRAY[
        'role.assign.operational_templates','role.assign.clinical_templates','role.assign.governance',
        'catalog.read','catalog.manage','schedule.manage','billing.policy.manage',
        'appointment.read','appointment.manage','queue.manage','report.read'
      ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
    ELSIF r.role_key='FACILITY_ADMIN' THEN
      INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
      SELECT r.tenant_id,r.id,p.permission_key FROM unnest(ARRAY[
        'role.assign.operational_templates','catalog.read','catalog.manage','schedule.manage',
        'billing.policy.manage','appointment.read','patient.read','patient.access.manage','patient.duplicate.review','report.read','billing.read'
      ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
    ELSIF r.role_key='RECEPTIONIST' THEN
      INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
      SELECT r.tenant_id,r.id,p.permission_key FROM unnest(ARRAY[
        'patient.read','patient.register','patient.identifier.manage','patient.duplicate.review','appointment.read',
        'appointment.manage','queue.manage','schedule.manage','catalog.read'
      ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
    ELSIF r.role_key='TRIAGE_NURSE' THEN
      INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
      SELECT r.tenant_id,r.id,p.permission_key FROM unnest(ARRAY[
        'patient.read','appointment.read','triage.read','triage.record','triage.escalate',
        'triage.handoff.acknowledge','triage.protocol.read'
      ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
    ELSIF r.role_key='CLINICIAN' THEN
      INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
      SELECT r.tenant_id,r.id,p.permission_key FROM unnest(ARRAY[
        'patient.read','appointment.read','triage.read','triage.record','triage.escalate',
        'triage.handoff.acknowledge','triage.protocol.read','encounter.read','encounter.create',
        'encounter.document','encounter.sign','encounter.amend','encounter.start','encounter.close',
        'encounter.cancel','order.read','order.create','order.cancel','order.authorize','order.schedule',
        'order.start','order.complete','order.reject','catalog.read','followup.manage'
      ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
    ELSIF r.role_key='CASHIER' THEN
      INSERT INTO public.tenant_role_permissions(tenant_id,role_id,permission_key)
      SELECT r.tenant_id,r.id,p.permission_key FROM unnest(ARRAY[
        'patient.read','billing.read','billing.manage','payment.collect','payment.reverse',
        'invoice.reconcile','report.read'
      ]::TEXT[]) p(permission_key) ON CONFLICT DO NOTHING;
    END IF;
  END LOOP;
END $$;
