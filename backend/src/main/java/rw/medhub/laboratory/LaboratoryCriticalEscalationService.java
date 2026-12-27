package rw.medhub.laboratory;

import java.util.*;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** Facility-governed critical-result escalation and acknowledgement workflow. */
@Service
public class LaboratoryCriticalEscalationService {
    private final JdbcTemplate db;
    private final MedHubAuthorization auth;
    private final AuditEventService audit;

    public LaboratoryCriticalEscalationService(JdbcTemplate db,MedHubAuthorization auth,AuditEventService audit) {
        this.db=db; this.auth=auth; this.audit=audit;
    }

    private UUID scope(UUID facility,String permission) {
        UUID tenant=TenantContext.getTenantId();
        if(tenant==null || !auth.hasPermission(facility,permission)) throw new AccessDeniedException("Permission denied");
        return tenant;
    }

    private UUID actor(UUID tenant) {
        var a=SecurityContextHolder.getContext().getAuthentication();
        if(!(a instanceof JwtAuthenticationToken jwt) || jwt.getToken().getIssuer()==null)
            throw new AccessDeniedException("Authenticated identity required");
        return db.queryForObject("""
            select u.id from app_users u join tenant_memberships m on m.user_id=u.id
            where m.tenant_id=? and m.membership_status='ACTIVE' and u.status='ACTIVE'
              and u.identity_issuer=? and u.identity_subject=?
            """,UUID.class,tenant,jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject());
    }

    private String required(String value) {
        if(!StringUtils.hasText(value)) throw new IllegalArgumentException("A non-empty value is required");
        return value.trim();
    }

    @Transactional
    public UUID createPolicy(UUID facility,int responseWindowMinutes,int repeatIntervalMinutes,int maxLevels) {
        UUID tenant=scope(facility,"lab.critical.escalation.manage"),user=actor(tenant);
        if(responseWindowMinutes<1 || responseWindowMinutes>1440 || repeatIntervalMinutes<1
            || repeatIntervalMinutes>1440 || maxLevels<1 || maxLevels>5)
            throw new IllegalArgumentException("Escalation windows must be 1..1440 minutes and levels 1..5");
        return db.queryForObject("""
            insert into lab_critical_escalation_policies(tenant_id,facility_id,response_window_minutes,
              repeat_interval_minutes,max_levels,created_by)
            values(?,?,?,?,?,?) returning id
            """,UUID.class,tenant,facility,responseWindowMinutes,repeatIntervalMinutes,maxLevels,user);
    }

    @Transactional
    public UUID addRecipient(UUID facility,UUID policyId,int level,UUID recipientUserId) {
        UUID tenant=scope(facility,"lab.critical.escalation.manage"),user=actor(tenant);
        if(level<1 || level>5) throw new IllegalArgumentException("Escalation level must be between 1 and 5");
        UUID membership=db.queryForObject("""
            select m.id from tenant_memberships m
            join app_users u on u.id=m.user_id and u.status='ACTIVE'
            join facility_memberships fm on fm.tenant_id=m.tenant_id and fm.membership_id=m.id
            where m.tenant_id=? and m.user_id=? and m.membership_status='ACTIVE'
              and fm.facility_id=?
            """,UUID.class,tenant,recipientUserId,facility);
        Integer permissionCount=db.queryForObject("""
            select count(*) from membership_role_assignments a
            join tenant_roles r on r.tenant_id=a.tenant_id and r.id=a.role_id and r.is_active
            join tenant_role_permissions rp on rp.tenant_id=r.tenant_id and rp.role_id=r.id
            where a.tenant_id=? and a.membership_id=? and a.revoked_at is null
              and (a.facility_id=? or (a.facility_id is null and r.scope='ORGANIZATION'))
              and rp.permission_key='lab.critical.acknowledge'
            """,Integer.class,tenant,membership,facility);
        if(permissionCount==null || permissionCount<1)
            throw new IllegalArgumentException("Escalation recipient must have the critical-result acknowledgement permission at this facility");
        return db.queryForObject("""
            insert into lab_critical_escalation_recipients(tenant_id,facility_id,policy_id,
              escalation_level,recipient_membership_id,recipient_user_id,created_by)
            values(?,?,?,?,?,?,?) returning id
            """,UUID.class,tenant,facility,policyId,level,membership,recipientUserId,user);
    }

    @Transactional
    public void approvePolicy(UUID facility,UUID policyId,String note) {
        UUID tenant=scope(facility,"lab.critical.escalation.manage"),user=actor(tenant);
        Map<String,Object> policy=db.queryForMap("""
            select status,created_by,max_levels from lab_critical_escalation_policies
            where tenant_id=? and facility_id=? and id=? for update
            """,tenant,facility,policyId);
        if(!"DRAFT".equals(policy.get("status"))) throw new IllegalArgumentException("Only a draft escalation policy can be approved");
        if(user.equals(policy.get("created_by"))) throw new AccessDeniedException("Independent clinical escalation policy approval required");
        int max=(Integer)policy.get("max_levels");
        for(int level=1;level<=max;level++) {
            Integer count=db.queryForObject("""
                select count(*) from lab_critical_escalation_recipients
                where tenant_id=? and facility_id=? and policy_id=? and escalation_level=?
                """,Integer.class,tenant,facility,policyId,level);
            if(count==null || count<1) throw new IllegalArgumentException("Every escalation level must have at least one backup recipient");
        }
        db.update("""
            update lab_critical_escalation_policies set status='APPROVED',approved_by=?,approved_at=now(),approval_note=?
            where tenant_id=? and facility_id=? and id=?
            """,user,required(note),tenant,facility,policyId);
        audit.record("lab.critical.escalation.policy.approved","lab_critical_escalation_policy",policyId.toString(),
            AuditEventService.Outcome.SUCCESS,"LAB_CRITICAL_ESCALATION",null,facility,Map.of());
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> inbox(UUID facility) {
        UUID tenant=scope(facility,"lab.critical.acknowledge"),user=actor(tenant);
        return db.queryForList("""
            select e.id,e.notification_id,e.escalation_level,e.status,e.delivery_status,e.created_at,
              e.delivered_at,e.acknowledged_at,e.acknowledgement_note,r.result_text,r.critical_reason,
              c.id as case_id,o.order_number,o.patient_id
            from lab_critical_escalation_events e
            join lab_critical_notifications n on n.tenant_id=e.tenant_id and n.facility_id=e.facility_id and n.id=e.notification_id
            join lab_results r on r.tenant_id=n.tenant_id and r.facility_id=n.facility_id and r.id=n.result_id
            join lab_cases c on c.tenant_id=n.tenant_id and c.facility_id=n.facility_id and c.id=n.case_id
            join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=o.tenant_id and p.id=o.patient_id and p.record_status='ACTIVE'
            where e.tenant_id=? and e.facility_id=? and e.recipient_user_id=? and e.event_type='NOTIFIED'
            order by e.created_at desc,e.id
            """,tenant,facility,user);
    }

    @Transactional
    public void acknowledge(UUID facility,UUID eventId,String note) {
        UUID tenant=scope(facility,"lab.critical.acknowledge"),user=actor(tenant);
        String reason=required(note);
        if(reason.length()<5) throw new IllegalArgumentException("A clinical acknowledgement note is required");
        Map<String,Object> event=db.queryForMap("""
            select e.notification_id,e.recipient_user_id,e.status
            from lab_critical_escalation_events e
            join lab_critical_notifications n on n.tenant_id=e.tenant_id
              and n.facility_id=e.facility_id and n.id=e.notification_id
            join lab_cases c on c.tenant_id=n.tenant_id and c.facility_id=n.facility_id and c.id=n.case_id
            join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=o.tenant_id and p.id=o.patient_id and p.record_status='ACTIVE'
            where e.tenant_id=? and e.facility_id=? and e.id=? for update of e
            """,tenant,facility,eventId);
        if(!user.equals(event.get("recipient_user_id")))
            throw new AccessDeniedException("Only the assigned escalation recipient may acknowledge this result");
        if(!"PENDING".equals(event.get("status"))) throw new IllegalArgumentException("Escalation event has already been acknowledged");
        db.update("""
            update lab_critical_escalation_events set status='ACKNOWLEDGED',acknowledged_by=?,
              acknowledged_at=now(),acknowledgement_note=?
            where tenant_id=? and facility_id=? and id=?
            """,user,reason,tenant,facility,eventId);
        audit.record("lab.critical.escalation.acknowledged","lab_critical_escalation_event",eventId.toString(),
            AuditEventService.Outcome.SUCCESS,"LAB_CRITICAL_ESCALATION",null,facility,
            Map.of("notificationId",event.get("notification_id").toString()));
    }

    /** Called only by the isolated worker profile after establishing TenantContext. */
    @Transactional
    public int escalateDueForTenant(UUID tenantId,int batchSize) {
        if(tenantId==null || !tenantId.equals(TenantContext.getTenantId()))
            throw new IllegalStateException("Matching tenant context is required");
        if(batchSize<1 || batchSize>100) throw new IllegalArgumentException("Batch size must be between 1 and 100");
        List<Map<String,Object>> due=db.queryForList("""
            select n.id as notification_id,n.facility_id,p.id as policy_id,p.max_levels,
              p.repeat_interval_minutes,coalesce(last_event.last_level,0) as last_level
            from lab_critical_notifications n
            join lab_critical_escalation_policies p on p.tenant_id=n.tenant_id
              and p.facility_id=n.facility_id and p.status='APPROVED'
            left join lateral (
              select max(e.escalation_level) as last_level,max(e.created_at) as last_created_at
              from lab_critical_escalation_events e
              where e.tenant_id=n.tenant_id and e.facility_id=n.facility_id and e.notification_id=n.id
            ) last_event on true
            where n.tenant_id=? and n.status='PENDING'
              and not exists(select 1 from lab_critical_escalation_events done
                where done.tenant_id=n.tenant_id and done.facility_id=n.facility_id
                  and done.notification_id=n.id and done.status in ('ACKNOWLEDGED','EXHAUSTED'))
              and coalesce(last_event.last_level,0)<=p.max_levels
              and case when coalesce(last_event.last_level,0)=0
                then n.created_at + p.response_window_minutes*interval '1 minute' <= now()
                else last_event.last_created_at + p.repeat_interval_minutes*interval '1 minute' <= now() end
            order by n.created_at,n.id limit ? for update of n skip locked
            """,tenantId,batchSize);
        int created=0;
        for(Map<String,Object> item:due) {
            UUID facility=(UUID)item.get("facility_id"),notification=(UUID)item.get("notification_id"),
                policy=(UUID)item.get("policy_id");
            int level=((Number)item.get("last_level")).intValue()+1;
            int maxLevels=((Number)item.get("max_levels")).intValue();
            if(level>maxLevels) {
                created+=db.update("""
                    insert into lab_critical_escalation_events(tenant_id,facility_id,notification_id,
                      escalation_level,event_type,status,delivery_status)
                    values(?,?,?,?,'EXHAUSTED','EXHAUSTED','NOT_APPLICABLE')
                    on conflict do nothing
                    """,tenantId,facility,notification,maxLevels);
                continue;
            }
            List<UUID> recipients=db.query("""
                select r.recipient_user_id from lab_critical_escalation_recipients r
                join tenant_memberships m on m.tenant_id=r.tenant_id and m.id=r.recipient_membership_id
                  and m.membership_status='ACTIVE'
                join facility_memberships fm on fm.tenant_id=m.tenant_id and fm.membership_id=m.id
                  and fm.facility_id=r.facility_id
                join membership_role_assignments a on a.tenant_id=m.tenant_id and a.membership_id=m.id
                  and a.revoked_at is null
                join tenant_roles tr on tr.tenant_id=a.tenant_id and tr.id=a.role_id and tr.is_active
                join tenant_role_permissions rp on rp.tenant_id=tr.tenant_id and rp.role_id=tr.id
                  and rp.permission_key='lab.critical.acknowledge'
                join app_users u on u.id=r.recipient_user_id and u.status='ACTIVE'
                where r.tenant_id=? and r.facility_id=? and r.policy_id=? and r.escalation_level=?
                  and (a.facility_id=r.facility_id or (a.facility_id is null and tr.scope='ORGANIZATION'))
                order by r.recipient_user_id
                """,(rs,row)->rs.getObject(1,UUID.class),tenantId,facility,policy,level);
            if(recipients.isEmpty()) {
                int inserted=db.update("""
                    insert into lab_critical_escalation_events(tenant_id,facility_id,notification_id,
                      escalation_level,event_type,status,delivery_status)
                    values(?,?,?,?,'EXHAUSTED','EXHAUSTED','NOT_APPLICABLE')
                    on conflict do nothing
                    """,tenantId,facility,notification,level);
                created+=inserted;
                continue;
            }
            for(UUID recipient:recipients) {
                int inserted=db.update("""
                    insert into lab_critical_escalation_events(tenant_id,facility_id,notification_id,
                      escalation_level,event_type,recipient_user_id,status,delivery_status,delivered_at)
                    values(?,?,?,?,'NOTIFIED',?,'PENDING','IN_APP_DELIVERED',now())
                    on conflict do nothing
                    """,tenantId,facility,notification,level,recipient);
                created+=inserted;
            }
        }
        return created;
    }
}
