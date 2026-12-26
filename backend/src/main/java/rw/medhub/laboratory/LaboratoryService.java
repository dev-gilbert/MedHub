package rw.medhub.laboratory;

import java.util.*;
import java.time.LocalDate;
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

@Service
public class LaboratoryService {
    private final JdbcTemplate db;
    private final MedHubAuthorization auth;
    private final AuditEventService audit;
    public LaboratoryService(JdbcTemplate db, MedHubAuthorization auth, AuditEventService audit) {
        this.db=db; this.auth=auth; this.audit=audit;
    }
    private UUID scope(UUID facility,String permission) {
        UUID t=TenantContext.getTenantId();
        if(t==null || !auth.hasPermission(facility,permission)) throw new AccessDeniedException("Permission denied");
        return t;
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
    private void event(UUID facility,UUID id,String action) {
        audit.record("lab."+action,"lab_case",id.toString(),AuditEventService.Outcome.SUCCESS,
            "LAB_WORKFLOW",null,facility,Map.of());
    }
    private static String required(String s) {
        if(!StringUtils.hasText(s)) throw new IllegalArgumentException("A non-empty value is required");
        return s.trim();
    }
    private Map<String,Object> lock(UUID t,UUID f,UUID id) {
        return db.queryForMap("""
            select c.status,c.order_id,c.specimen_reference from lab_cases c
            join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=o.tenant_id and p.id=o.patient_id and p.record_status='ACTIVE'
            where c.tenant_id=? and c.facility_id=? and c.id=? for update of c
            """,t,f,id);
    }
    @Transactional
    public UUID register(UUID f,UUID order) {
        UUID t=scope(f,"lab.specimen"), user=actor(t);
        Integer n=db.queryForObject("""
            select count(*) from clinical_orders o
            join service_catalog s on s.tenant_id=o.tenant_id and s.id=o.service_id and s.facility_id=o.facility_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=o.tenant_id and p.id=o.patient_id and p.record_status='ACTIVE'
            where o.tenant_id=? and o.facility_id=? and o.id=? and s.category='LABORATORY'
              and o.status in ('AUTHORIZED','SCHEDULED','IN_PROGRESS')
            """,Integer.class,t,f,order);
        if(n==null || n!=1) throw new IllegalArgumentException("An accessible authorized laboratory order is required");
        UUID id=db.queryForObject("""
            insert into lab_cases(tenant_id,facility_id,order_id,created_by) values(?,?,?,?) returning id
            """,UUID.class,t,f,order,user);
        event(f,id,"registered"); return id;
    }
    @Transactional(readOnly=true)
    public Map<String,Object> turnaroundMetrics(UUID facility,LocalDate from,LocalDate to) {
        UUID tenant=scope(facility,"lab.read");
        if(from==null || to==null || from.isAfter(to) || to.isAfter(LocalDate.now()))
            throw new IllegalArgumentException("A valid completed date range is required");
        if(java.time.temporal.ChronoUnit.DAYS.between(from,to)>365)
            throw new IllegalArgumentException("Turnaround reporting range cannot exceed 366 days");
        return db.queryForMap("""
            SELECT count(*) AS total_cases,
              count(*) FILTER(WHERE c.status='FINAL') AS completed_cases,
              count(*) FILTER(WHERE c.status='REJECTED') AS rejected_cases,
              count(*) FILTER(WHERE c.status IN ('REQUESTED','COLLECTED','RECEIVED')) AS open_cases,
              coalesce(round(avg(extract(epoch from (c.collected_at-c.created_at))/60)::numeric,2),0) AS order_to_collection_avg_minutes,
              coalesce(round((percentile_cont(0.50) WITHIN GROUP(ORDER BY extract(epoch from (c.collected_at-c.created_at))/60) FILTER(WHERE c.collected_at IS NOT NULL))::numeric,2),0) AS order_to_collection_p50_minutes,
              coalesce(round(avg(extract(epoch from (c.received_at-c.collected_at))/60)::numeric,2),0) AS collection_to_receipt_avg_minutes,
              coalesce(round(avg(extract(epoch from (result.verified_at-c.received_at))/60)::numeric,2),0) AS receipt_to_verification_avg_minutes,
              count(*) FILTER(WHERE c.status='REQUESTED' AND c.created_at<now()-interval '2 hours') AS requested_over_two_hours,
              coalesce(round(max(extract(epoch from (now()-c.created_at))/60) FILTER(WHERE c.status='REQUESTED')::numeric,2),0) AS oldest_requested_age_minutes
            FROM lab_cases c
            LEFT JOIN LATERAL (
              SELECT max(r.verified_at) AS verified_at FROM lab_results r
              WHERE r.tenant_id=c.tenant_id AND r.facility_id=c.facility_id AND r.case_id=c.id
            ) result ON true
            WHERE c.tenant_id=? AND c.facility_id=? AND c.created_at>=? AND c.created_at<?::date+interval '1 day'
            """,tenant,facility,from,to);
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> worklist(UUID f) {
        UUID t=scope(f,"lab.read");
        return db.queryForList("""
            select c.id,c.order_id,c.status,c.specimen_reference,c.collected_at,c.received_at,
              c.rejection_reason,c.collected_by,c.received_by,c.rejected_by,c.rejected_at,o.patient_id,o.order_number,o.priority_code
            from lab_cases c join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            where c.tenant_id=? and c.facility_id=? order by c.created_at,c.id
            """,t,f);
    }
    @Transactional
    public void specimen(UUID f,UUID id,String action,String detail) {
        UUID t=scope(f,"lab.specimen"), user=actor(t); Map<String,Object> row=lock(t,f,id);
        String state=(String)row.get("status");
        switch(action) {
            case "COLLECT" -> {
                if(!Set.of("REQUESTED","REJECTED").contains(state)) throw new IllegalArgumentException("Specimen cannot be collected or recollected");
                db.update("update lab_cases set status='COLLECTED',specimen_reference=?,collected_at=now(),collected_by=?,received_at=NULL,received_by=NULL,rejection_reason=NULL,rejected_at=NULL,rejected_by=NULL where tenant_id=? and facility_id=? and id=?",required(detail),user,t,f,id);
            }
            case "RECEIVE" -> {
                if(!state.equals("COLLECTED")) throw new IllegalArgumentException("Specimen cannot be received");
                db.update("update lab_cases set status='RECEIVED',received_at=now(),received_by=? where tenant_id=? and facility_id=? and id=?",user,t,f,id);
            }
            case "REJECT" -> {
                if(!Set.of("COLLECTED","RECEIVED").contains(state)) throw new IllegalArgumentException("Specimen cannot be rejected");
                db.update("update lab_cases set status='REJECTED',rejection_reason=?,rejected_by=?,rejected_at=now() where tenant_id=? and facility_id=? and id=?",required(detail),user,t,f,id);
            }
            default -> throw new IllegalArgumentException("Unsupported specimen action");
        }
        event(f,id,"specimen."+action.toLowerCase(Locale.ROOT));
    }
    @Transactional
    public void draft(UUID f,UUID id,String result) {
        UUID t=scope(f,"lab.enter"), user=actor(t);
        if(!"RECEIVED".equals(lock(t,f,id).get("status"))) throw new IllegalArgumentException("Received specimen required");
        db.update("""
            insert into lab_drafts(tenant_id,facility_id,case_id,result_text,entered_by) values(?,?,?,?,?)
            on conflict(tenant_id,facility_id,case_id) do update set result_text=excluded.result_text,
              entered_by=excluded.entered_by,entered_at=now()
            """,t,f,id,required(result),user);
        event(f,id,"drafted");
    }
    @Transactional
    public UUID verify(UUID f,UUID id) {
        UUID t=scope(f,"lab.verify"), user=actor(t);
        if(!"RECEIVED".equals(lock(t,f,id).get("status"))) throw new IllegalArgumentException("Received specimen required");
        Map<String,Object> d=db.queryForMap("select result_text,entered_by from lab_drafts where tenant_id=? and facility_id=? and case_id=?",t,f,id);
        if(user.equals(d.get("entered_by"))) throw new AccessDeniedException("Independent verification required");
        UUID result=db.queryForObject("""
            insert into lab_results(tenant_id,facility_id,case_id,result_text,entered_by,verified_by)
            values(?,?,?,?,?,?) returning id
            """,UUID.class,t,f,id,d.get("result_text"),d.get("entered_by"),user);
        db.update("update lab_cases set status='FINAL' where tenant_id=? and facility_id=? and id=?",t,f,id);
        db.update("delete from lab_drafts where tenant_id=? and facility_id=? and case_id=?",t,f,id);
        event(f,id,"verified"); return result;
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> results(UUID f,UUID id) {
        UUID t=scope(f,"lab.read");
        return db.queryForList("""
            select r.id,r.result_text,r.entered_by,r.entered_at,r.verified_by,r.verified_at,r.amends_id,r.amendment_reason
            from lab_results r join lab_cases c on c.tenant_id=r.tenant_id and c.facility_id=r.facility_id and c.id=r.case_id
            join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            where r.tenant_id=? and r.facility_id=? and r.case_id=? order by r.verified_at,r.id
            """,t,f,id);
    }
    @Transactional
    public void amendmentDraft(UUID f,UUID id,String result,String reason) {
        UUID t=scope(f,"lab.enter"),user=actor(t);
        if(!"FINAL".equals(lock(t,f,id).get("status"))) throw new IllegalArgumentException("Final result required");
        UUID latest=db.queryForObject("""
            select r.id from lab_results r where r.tenant_id=? and r.facility_id=? and r.case_id=?
            and not exists(select 1 from lab_results n where n.amends_id=r.id)
            """,UUID.class,t,f,id);
        db.update("""
            insert into lab_drafts(tenant_id,facility_id,case_id,result_text,entered_by,amends_id,amendment_reason)
            values(?,?,?,?,?,?,?) on conflict(tenant_id,facility_id,case_id) do update
            set result_text=excluded.result_text,entered_by=excluded.entered_by,entered_at=now(),
                amends_id=excluded.amends_id,amendment_reason=excluded.amendment_reason
            """,t,f,id,required(result),user,latest,required(reason));
        event(f,id,"amendment.drafted");
    }
    @Transactional
    public UUID verifyAmendment(UUID f,UUID id) {
        UUID t=scope(f,"lab.verify"),user=actor(t);
        if(!"FINAL".equals(lock(t,f,id).get("status"))) throw new IllegalArgumentException("Final result required");
        var d=db.queryForMap("select result_text,entered_by,amends_id,amendment_reason from lab_drafts where tenant_id=? and facility_id=? and case_id=? and amends_id is not null",t,f,id);
        if(user.equals(d.get("entered_by"))) throw new AccessDeniedException("Independent verification required");
        UUID result=db.queryForObject("""
            insert into lab_results(tenant_id,facility_id,case_id,result_text,entered_by,verified_by,amends_id,amendment_reason)
            values(?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,id,d.get("result_text"),d.get("entered_by"),user,d.get("amends_id"),d.get("amendment_reason"));
        db.update("delete from lab_drafts where tenant_id=? and facility_id=? and case_id=?",t,f,id);
        event(f,id,"amendment.verified"); return result;
    }
}
