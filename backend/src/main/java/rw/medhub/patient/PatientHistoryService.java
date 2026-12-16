package rw.medhub.patient;

import java.util.*;

import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PatientHistoryService {
    private final JdbcTemplate jdbc;
    private final MedHubAuthorization authorization;
    private final AuditEventService audit;

    public PatientHistoryService(JdbcTemplate jdbc, MedHubAuthorization authorization, AuditEventService audit) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
    }

    @Transactional
    public FinancialHistory financialHistory(UUID facilityId, UUID survivorId) {
        require(facilityId, "patient.read");
        require(facilityId, "billing.read");
        List<UUID> identities = resolveAuthorizedIdentitySet(facilityId, survivorId);
        String in = placeholders(identities.size());
        UUID tenant = tenant();

        List<Map<String,Object>> invoices = jdbc.queryForList("""
            select i.id as invoice_id, i.patient_id as source_patient_id,
                   source.medical_record_number as source_medical_record_number,
                   i.invoice_number, i.status, i.billing_policy, i.currency,
                   i.subtotal, i.tax_total, i.total, i.amount_paid,
                   (i.total-i.amount_paid) as outstanding_amount,
                   i.issued_at, i.due_at, i.created_at,
                   e.encounter_number, e.started_at as encounter_started_at
              from invoices i
              join patient_records source on source.tenant_id=i.tenant_id and source.id=i.patient_id
              left join encounters e on e.tenant_id=i.tenant_id and e.facility_id=i.facility_id and e.id=i.encounter_id
             where i.tenant_id=? and i.facility_id=? and i.patient_id in (%s)
             order by coalesce(i.issued_at,i.created_at) desc, i.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> lines = jdbc.queryForList("""
            select l.id as line_id, i.id as invoice_id, i.invoice_number,
                   l.description, l.quantity, l.unit_price, l.line_total, l.created_at
              from invoice_lines l join invoices i on i.tenant_id=l.tenant_id and i.id=l.invoice_id
             where i.tenant_id=? and i.facility_id=? and i.patient_id in (%s)
             order by l.created_at,l.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> payments = jdbc.queryForList("""
            select p.id as payment_id, i.id as invoice_id, i.invoice_number,
                   i.patient_id as source_patient_id, p.payment_number, p.method,
                   p.status, p.amount, p.currency, p.external_reference,
                   p.received_at, p.reversal_reason, p.reversed_at
              from payments p join invoices i
                on i.tenant_id=p.tenant_id and i.facility_id=p.facility_id and i.id=p.invoice_id
             where p.tenant_id=? and p.facility_id=? and i.patient_id in (%s)
             order by p.received_at,p.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> refunds = jdbc.queryForList("""
            select r.id as refund_id, i.id as invoice_id, i.invoice_number,
                   i.patient_id as source_patient_id, r.payment_id, r.refund_number,
                   r.amount, r.currency, r.reason, r.external_reference, r.refunded_at
              from payment_refunds r join invoices i
                on i.tenant_id=r.tenant_id and i.facility_id=r.facility_id and i.id=r.invoice_id
             where r.tenant_id=? and r.facility_id=? and i.patient_id in (%s)
             order by r.refunded_at,r.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> receipts = jdbc.queryForList("""
            select r.id as receipt_id, r.payment_id, p.payment_number,
                   i.invoice_number, i.patient_id as source_patient_id,
                   r.receipt_number, r.issued_at, r.receipt_snapshot
              from payment_receipts r
              join payments p on p.tenant_id=r.tenant_id and p.facility_id=r.facility_id and p.id=r.payment_id
              join invoices i on i.tenant_id=p.tenant_id and i.facility_id=p.facility_id and i.id=p.invoice_id
             where r.tenant_id=? and r.facility_id=? and i.patient_id in (%s)
             order by r.issued_at,r.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> refundReceipts = jdbc.queryForList("""
            select rr.id as receipt_id, rr.refund_id, r.refund_number,
                   i.invoice_number, i.patient_id as source_patient_id,
                   rr.receipt_number, rr.issued_at, rr.receipt_snapshot
              from payment_refund_receipts rr
              join payment_refunds r on r.tenant_id=rr.tenant_id and r.facility_id=rr.facility_id and r.id=rr.refund_id
              join invoices i on i.tenant_id=r.tenant_id and i.facility_id=r.facility_id and i.id=r.invoice_id
             where rr.tenant_id=? and rr.facility_id=? and i.patient_id in (%s)
             order by rr.issued_at,rr.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> mergeHistory = mergeHistory(tenant, facilityId, identities);
        audit.record("patient.history.financial.read", "patient_identity_set", survivorId.toString(),
            AuditEventService.Outcome.SUCCESS, "AUTHORIZED_READ", null, facilityId,
            Map.of("identity_count", identities.size(), "invoice_count", invoices.size(),
                "payment_count", payments.size(), "refund_count", refunds.size()));

        return new FinancialHistory(survivorId, identities, mergeHistory, invoices, lines, payments, refunds, receipts, refundReceipts);
    }

    @Transactional
    public ClinicalHistory clinicalHistory(UUID facilityId, UUID survivorId) {
        require(facilityId, "patient.read");
        require(facilityId, "encounter.read");
        List<UUID> identities = resolveAuthorizedIdentitySet(facilityId, survivorId);
        String in = placeholders(identities.size());
        UUID tenant = tenant();

        List<Map<String,Object>> appointments = jdbc.queryForList("""
            select a.id,coalesce(prov.original_patient_id,a.patient_id) as source_patient_id,
                   source.medical_record_number as source_medical_record_number,
                   a.appointment_number,a.appointment_type,a.status,a.starts_at,a.ends_at,a.reason,a.created_at
              from appointments a
              left join lateral (
                select original_patient_id from patient_merge_record_provenance
                 where tenant_id=a.tenant_id and facility_id=a.facility_id
                   and resource_type='APPOINTMENT' and resource_id=a.id
                 order by captured_at limit 1
              ) prov on true
              join patient_records source on source.tenant_id=a.tenant_id
                and source.id=coalesce(prov.original_patient_id,a.patient_id)
             where a.tenant_id=? and a.facility_id=? and a.patient_id in (%s)
             order by a.starts_at desc,a.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> encounters = jdbc.queryForList("""
            select e.id,coalesce(prov.original_patient_id,e.patient_id) as source_patient_id,
                   source.medical_record_number as source_medical_record_number,
                   e.encounter_number,e.encounter_type,e.status,e.started_at,e.ended_at,
                   e.attending_user_id,e.created_by
              from encounters e
              left join lateral (
                select original_patient_id from patient_merge_record_provenance
                 where tenant_id=e.tenant_id and facility_id=e.facility_id
                   and resource_type='ENCOUNTER' and resource_id=e.id
                 order by captured_at limit 1
              ) prov on true
              join patient_records source on source.tenant_id=e.tenant_id
                and source.id=coalesce(prov.original_patient_id,e.patient_id)
             where e.tenant_id=? and e.facility_id=? and e.patient_id in (%s)
             order by e.started_at desc,e.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> queueTickets = jdbc.queryForList("""
            select q.id,coalesce(prov.original_patient_id,q.patient_id) as source_patient_id,
                   source.medical_record_number as source_medical_record_number,
                   q.ticket_number,q.status,q.priority_code,q.arrived_at,q.called_at,
                   q.service_started_at,q.completed_at
              from queue_tickets q
              left join lateral (
                select original_patient_id from patient_merge_record_provenance
                 where tenant_id=q.tenant_id and facility_id=q.facility_id
                   and resource_type='QUEUE_TICKET' and resource_id=q.id
                 order by captured_at limit 1
              ) prov on true
              join patient_records source on source.tenant_id=q.tenant_id
                and source.id=coalesce(prov.original_patient_id,q.patient_id)
             where q.tenant_id=? and q.facility_id=? and q.patient_id in (%s)
             order by q.arrived_at desc,q.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> triage = jdbc.queryForList("""
            select t.id,coalesce(prov.original_patient_id,t.patient_id) as source_patient_id,
                   source.medical_record_number as source_medical_record_number,
                   linked.encounter_id,linked.encounter_number,
                   case linked.match_count when 0 then 'UNLINKED' when 1 then 'LINKED' else 'AMBIGUOUS' end
                     as encounter_link_status,
                   t.appointment_id,t.queue_ticket_id,t.observed_at,
                   t.temperature_c,t.systolic_bp,t.diastolic_bp,t.pulse_bpm,
                   t.respiratory_rate,t.oxygen_saturation,t.weight_kg,t.height_cm,t.pain_score,
                   t.acuity_code,t.protocol_code,t.protocol_version,t.escalation_reason,t.handoff_to,t.notes
              from triage_observations t
              left join lateral (
                select count(*)::integer as match_count,
                       case when count(*)=1 then (array_agg(e.id order by e.started_at desc,e.id))[1] end as encounter_id,
                       case when count(*)=1 then (array_agg(e.encounter_number order by e.started_at desc,e.id))[1] end as encounter_number
                  from encounters e
                 where e.tenant_id=t.tenant_id and e.facility_id=t.facility_id
                   and e.patient_id=t.patient_id
                   and (
                     (t.queue_ticket_id is not null and e.queue_ticket_id=t.queue_ticket_id)
                     or
                     (t.appointment_id is not null and e.appointment_id=t.appointment_id
                       and (t.queue_ticket_id is null or e.queue_ticket_id is null))
                   )
              ) linked on true
              left join lateral (
                select original_patient_id from patient_merge_record_provenance
                 where tenant_id=t.tenant_id and facility_id=t.facility_id
                   and resource_type='TRIAGE_OBSERVATION' and resource_id=t.id
                 order by captured_at limit 1
              ) prov on true
              join patient_records source on source.tenant_id=t.tenant_id
                and source.id=coalesce(prov.original_patient_id,t.patient_id)
             where t.tenant_id=? and t.facility_id=? and t.patient_id in (%s)
             order by t.observed_at desc,t.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> notes = jdbc.queryForList("""
            select n.id,coalesce(encounter_prov.original_patient_id,e.patient_id) as source_patient_id,
                   source.medical_record_number as source_medical_record_number,e.encounter_number,
                   n.note_type,n.version_number,n.status,n.content,n.created_by,
                   n.signed_by,n.signed_at,n.amends_note_id,n.amendment_reason,n.created_at
              from encounter_notes n join encounters e
                on e.tenant_id=n.tenant_id and e.facility_id=n.facility_id and e.id=n.encounter_id
              left join lateral (
                select original_patient_id from patient_merge_record_provenance
                 where tenant_id=e.tenant_id and facility_id=e.facility_id
                   and resource_type='ENCOUNTER' and resource_id=e.id
                 order by captured_at limit 1
              ) encounter_prov on true
              join patient_records source on source.tenant_id=e.tenant_id
                and source.id=coalesce(encounter_prov.original_patient_id,e.patient_id)
             where n.tenant_id=? and n.facility_id=? and e.patient_id in (%s)
             order by n.created_at desc,n.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> diagnoses = jdbc.queryForList("""
            select d.id,coalesce(encounter_prov.original_patient_id,e.patient_id) as source_patient_id,
                   source.medical_record_number as source_medical_record_number,e.encounter_number,
                   d.code_system,d.code,d.display_text,d.diagnosis_type,d.clinical_status,
                   d.recorded_by,d.recorded_at
              from encounter_diagnoses d join encounters e
                on e.tenant_id=d.tenant_id and e.facility_id=d.facility_id and e.id=d.encounter_id
              left join lateral (
                select original_patient_id from patient_merge_record_provenance
                 where tenant_id=e.tenant_id and facility_id=e.facility_id
                   and resource_type='ENCOUNTER' and resource_id=e.id
                 order by captured_at limit 1
              ) encounter_prov on true
              join patient_records source on source.tenant_id=e.tenant_id
                and source.id=coalesce(encounter_prov.original_patient_id,e.patient_id)
             where d.tenant_id=? and d.facility_id=? and e.patient_id in (%s)
             order by d.recorded_at desc,d.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> followUpTasks = jdbc.queryForList("""
            select f.id,coalesce(prov.original_patient_id,f.patient_id) as source_patient_id,
                   source.medical_record_number as source_medical_record_number,
                   f.due_at,f.task_type,f.instructions,f.status,f.assigned_to,
                   f.completed_at,f.completion_note,f.created_at
              from follow_up_tasks f
              left join lateral (
                select original_patient_id from patient_merge_record_provenance
                 where tenant_id=f.tenant_id and facility_id=f.facility_id
                   and resource_type='FOLLOW_UP_TASK' and resource_id=f.id
                 order by captured_at limit 1
              ) prov on true
              join patient_records source on source.tenant_id=f.tenant_id
                and source.id=coalesce(prov.original_patient_id,f.patient_id)
             where f.tenant_id=? and f.facility_id=? and f.patient_id in (%s)
             order by f.due_at desc,f.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> orders = jdbc.queryForList("""
            select o.id,coalesce(prov.original_patient_id,o.patient_id) as source_patient_id,
                   source.medical_record_number as source_medical_record_number,
                   o.order_number,o.status,o.priority_code,o.clinical_indication,o.ordered_at,
                   o.completed_at,o.cancelled_at,o.cancellation_reason,
                   e.encounter_number,s.service_code,s.display_name as service_name
              from clinical_orders o
              left join lateral (
                select original_patient_id from patient_merge_record_provenance
                 where tenant_id=o.tenant_id and facility_id=o.facility_id
                   and resource_type='CLINICAL_ORDER' and resource_id=o.id
                 order by captured_at limit 1
              ) prov on true
              join patient_records source on source.tenant_id=o.tenant_id
                and source.id=coalesce(prov.original_patient_id,o.patient_id)
              join encounters e on e.tenant_id=o.tenant_id and e.facility_id=o.facility_id and e.id=o.encounter_id
              join service_catalog s on s.tenant_id=o.tenant_id and s.id=o.service_id
             where o.tenant_id=? and o.facility_id=? and o.patient_id in (%s)
             order by o.ordered_at desc,o.id
            """.formatted(in), bind(tenant, facilityId, identities));

        List<Map<String,Object>> mergeHistory = mergeHistory(tenant, facilityId, identities);
        List<Map<String,Object>> recordProvenance = recordProvenance(tenant, facilityId, identities);
        audit.record("patient.history.clinical.read", "patient_identity_set", survivorId.toString(),
            AuditEventService.Outcome.SUCCESS, "AUTHORIZED_READ", null, facilityId,
            Map.of("identity_count", identities.size(), "encounter_count", encounters.size(),
                "note_count", notes.size(), "triage_count", triage.size(),
                "queue_ticket_count", queueTickets.size(), "follow_up_count", followUpTasks.size()));

        List<Map<String,Object>> auditEvents = List.of();
        if (authorization.hasPermission(facilityId, "audit.read")) {
            List<String> resourceIds = new ArrayList<>();
            resourceIds.add(survivorId.toString());
            for (List<Map<String,Object>> rows : List.of(appointments, queueTickets, encounters, triage, notes, diagnoses, orders, followUpTasks)) {
                for (Map<String,Object> row : rows) {
                    Object id = row.get("id");
                    if (id != null) resourceIds.add(id.toString());
                }
            }
            String auditIn = placeholders(resourceIds.size());
            List<Object> auditArgs = new ArrayList<>();
            auditArgs.add(tenant);
            auditArgs.add(facilityId);
            auditArgs.addAll(resourceIds);
            auditEvents = jdbc.queryForList("""
                select a.id,a.actor_user_id,u.display_name as actor_display_name,
                       a.action,a.resource_type,a.resource_id,a.outcome,a.reason_code,
                       a.correlation_id,a.occurred_at
                  from audit_events a
                  left join app_users u on u.id=a.actor_user_id
                 where a.tenant_id=? and a.facility_id=? and a.resource_id in (%s)
                 order by a.occurred_at desc,a.id
                 limit 250
                """.formatted(auditIn), auditArgs.toArray());
        }

        return new ClinicalHistory(survivorId, identities, mergeHistory, recordProvenance,
            appointments, queueTickets, encounters, triage, notes, diagnoses, orders, followUpTasks, auditEvents);
    }



    private List<Map<String,Object>> recordProvenance(UUID tenant, UUID facilityId, List<UUID> identities) {
        String in = placeholders(identities.size());
        return jdbc.queryForList("""
            select p.id,p.resource_type,p.resource_id,p.original_patient_id,
                   original.medical_record_number as original_medical_record_number,
                   p.surviving_patient_id,survivor.medical_record_number as surviving_medical_record_number,
                   p.merge_request_id,p.captured_at
              from patient_merge_record_provenance p
              join patient_records original on original.tenant_id=p.tenant_id and original.id=p.original_patient_id
              join patient_records survivor on survivor.tenant_id=p.tenant_id and survivor.id=p.surviving_patient_id
             where p.tenant_id=? and p.facility_id=?
               and (p.original_patient_id in (%s) or p.surviving_patient_id in (%s))
             order by p.captured_at,p.id
            """.formatted(in,in), mergeHistoryBind(tenant,facilityId,identities));
    }

    private List<Map<String,Object>> mergeHistory(UUID tenant, UUID facilityId, List<UUID> identities) {
        String in = placeholders(identities.size());
        return jdbc.queryForList("""
            select h.id,h.surviving_patient_id,h.merged_patient_id,
                   survivor.medical_record_number as surviving_medical_record_number,
                   source.medical_record_number as merged_medical_record_number,
                   h.reason,h.approved_by,h.executed_by,h.merged_at,h.provenance
              from patient_merge_history h
              join patient_records survivor on survivor.tenant_id=h.tenant_id and survivor.id=h.surviving_patient_id
              join patient_records source on source.tenant_id=h.tenant_id and source.id=h.merged_patient_id
             where h.tenant_id=? and h.facility_id=?
               and (h.surviving_patient_id in (%s) or h.merged_patient_id in (%s))
             order by h.merged_at,h.id
            """.formatted(in, in), mergeHistoryBind(tenant, facilityId, identities));
    }

    private List<UUID> resolveAuthorizedIdentitySet(UUID facilityId, UUID survivorId) {
        UUID tenant = tenant();
        Boolean accessible = jdbc.queryForObject("""
            select exists(
              select 1 from patient_records p
              join patient_facility_access a on a.tenant_id=p.tenant_id and a.patient_id=p.id
               where p.tenant_id=? and p.id=? and p.record_status='ACTIVE'
                 and a.facility_id=? and a.access_status='ACTIVE'
            )
            """, Boolean.class, tenant, survivorId, facilityId);
        if (!Boolean.TRUE.equals(accessible)) {
            throw new IllegalArgumentException("Active patient identity is not accessible at this facility");
        }

        return jdbc.query("""
            with recursive identity_set(patient_id,depth,path) as (
              select p.id,0,array[p.id]::uuid[]
                from patient_records p
               where p.tenant_id=? and p.id=? and p.record_status='ACTIVE'
              union all
              select source.id, current.depth+1, current.path || source.id
                from identity_set current
                join patient_merge_history h
                  on h.tenant_id=? and h.facility_id=?
                 and h.surviving_patient_id=current.patient_id
                join patient_records source
                  on source.tenant_id=h.tenant_id and source.id=h.merged_patient_id
                 and source.record_status='MERGED'
                 and source.merged_into_patient_id=h.surviving_patient_id
               where not source.id=any(current.path)
            )
            select distinct patient_id from identity_set order by patient_id
            """, (rs, row) -> rs.getObject(1, UUID.class), tenant, survivorId, tenant, facilityId);
    }

    private void require(UUID facilityId, String permission) {
        if (TenantContext.getTenantId() == null) throw new IllegalStateException("Tenant context is required");
        if (!authorization.hasPermission(facilityId, permission)) {
            throw new org.springframework.security.access.AccessDeniedException("Permission denied");
        }
    }

    private UUID tenant() {
        UUID value = TenantContext.getTenantId();
        if (value == null) throw new IllegalStateException("Tenant context is required");
        return value;
    }

    private static String placeholders(int count) {
        if (count < 1) throw new IllegalStateException("Patient identity set is empty");
        return String.join(",", Collections.nCopies(count, "?"));
    }

    private static Object[] bind(UUID tenant, UUID facility, List<UUID> identities) {
        List<Object> values = new ArrayList<>();
        values.add(tenant);
        values.add(facility);
        values.addAll(identities);
        return values.toArray();
    }

    private static Object[] mergeHistoryBind(UUID tenant, UUID facility, List<UUID> identities) {
        List<Object> values = new ArrayList<>();
        values.add(tenant);
        values.add(facility);
        values.addAll(identities);
        values.addAll(identities);
        return values.toArray();
    }

    public record FinancialHistory(UUID survivingPatientId, List<UUID> includedPatientIdentities,
        List<Map<String,Object>> mergeHistory, List<Map<String,Object>> invoices, List<Map<String,Object>> invoiceLines,
        List<Map<String,Object>> payments, List<Map<String,Object>> refunds,
        List<Map<String,Object>> paymentReceipts, List<Map<String,Object>> refundReceipts) {}

    public record ClinicalHistory(UUID survivingPatientId, List<UUID> includedPatientIdentities,
        List<Map<String,Object>> mergeHistory, List<Map<String,Object>> recordProvenance,
        List<Map<String,Object>> appointments, List<Map<String,Object>> queueTickets,
        List<Map<String,Object>> encounters, List<Map<String,Object>> triageObservations,
        List<Map<String,Object>> clinicalNotes, List<Map<String,Object>> diagnoses,
        List<Map<String,Object>> clinicalOrders, List<Map<String,Object>> followUpTasks,
        List<Map<String,Object>> auditEvents) {}
}
