package rw.medhub.patient;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Duplicate adjudication and patient merge. Source identity and immutable
 * provenance are retained. Any child-row conflict aborts the complete transaction.
 */
@Service
public class PatientDuplicateMergeService {
    private final JdbcTemplate jdbc;
    private final MedHubAuthorization authorization;
    private final AuditEventService audit;

    public PatientDuplicateMergeService(JdbcTemplate jdbc, MedHubAuthorization authorization, AuditEventService audit) {
        this.jdbc=jdbc; this.authorization=authorization; this.audit=audit;
    }


    @Transactional(readOnly=true)
    public java.util.List<Map<String,Object>> duplicateReviews(UUID facilityId) {
        require(facilityId,"patient.duplicate.review");
        return jdbc.queryForList("""
          select r.id,r.candidate_patient_id,r.possible_match_patient_id,r.status,r.match_basis,
                 r.review_reason,r.reviewer_user_id,r.reviewed_at,r.created_at,
                 c.medical_record_number as candidate_mrn,c.given_name as candidate_given_name,
                 c.family_name as candidate_family_name,c.date_of_birth as candidate_dob,
                 p.medical_record_number as match_mrn,p.given_name as match_given_name,
                 p.family_name as match_family_name,p.date_of_birth as match_dob
            from patient_duplicate_reviews r
            join patient_records c on c.tenant_id=r.tenant_id and c.id=r.candidate_patient_id
            join patient_records p on p.tenant_id=r.tenant_id and p.id=r.possible_match_patient_id
           where r.tenant_id=? and r.facility_id=?
           order by case r.status when 'OPEN' then 0 when 'CONFIRMED_DUPLICATE' then 1 else 2 end,
                    r.created_at desc,r.id limit 250
          """,tenant(),facilityId);
    }

    @Transactional(readOnly=true)
    public java.util.List<Map<String,Object>> mergeRequests(UUID facilityId) {
        require(facilityId,"patient.duplicate.review");
        return jdbc.queryForList("""
          select r.id,r.duplicate_review_id,r.surviving_patient_id,r.merged_patient_id,
                 r.proposed_by,r.proposal_reason,r.status,r.approved_by,r.approval_reason,
                 r.approved_at,r.executed_at,r.created_at,
                 s.medical_record_number as survivor_mrn,s.given_name as survivor_given_name,s.family_name as survivor_family_name,
                 m.medical_record_number as merged_mrn,m.given_name as merged_given_name,m.family_name as merged_family_name
            from patient_merge_requests r
            join patient_records s on s.tenant_id=r.tenant_id and s.id=r.surviving_patient_id
            join patient_records m on m.tenant_id=r.tenant_id and m.id=r.merged_patient_id
           where r.tenant_id=? and r.facility_id=?
           order by r.created_at desc,r.id limit 250
          """,tenant(),facilityId);
    }

    @Transactional
    public void decideReview(UUID facilityId, UUID reviewId, String decision, String reason) {
        require(facilityId,"patient.duplicate.review");
        if (!java.util.Set.of("CONFIRMED_DUPLICATE","NOT_DUPLICATE","ESCALATED").contains(decision)
            || !StringUtils.hasText(reason) || reason.trim().length()<5)
            throw new IllegalArgumentException("A supported decision and reason are required");
        UUID tenant=tenant(), actor=actor(tenant);
        Integer changed=jdbc.update("""
            update patient_duplicate_reviews
               set status=?, reviewer_user_id=?, review_reason=?, reviewed_at=now()
             where tenant_id=? and facility_id=? and id=? and status='OPEN'
            """,decision,actor,reason.trim(),tenant,facilityId,reviewId);
        if(changed!=1) throw new IllegalStateException("Duplicate review is not open or was already decided");
        audit.record("patient.duplicate_review.decided","patient_duplicate_review",reviewId.toString(),
            AuditEventService.Outcome.SUCCESS,decision,null,facilityId,Map.of("decision",decision));
    }

    @Transactional
    public UUID proposeMerge(UUID facilityId, UUID reviewId, UUID survivorId, UUID sourceId, String reason) {
        require(facilityId,"patient.duplicate.merge.propose");
        if(survivorId.equals(sourceId) || !StringUtils.hasText(reason) || reason.trim().length()<10)
            throw new IllegalArgumentException("Distinct patient records and a detailed merge reason are required");
        UUID tenant=tenant(), actor=actor(tenant);
        UUID requestId=jdbc.queryForObject("""
            insert into patient_merge_requests(
              tenant_id,facility_id,duplicate_review_id,surviving_patient_id,merged_patient_id,proposed_by,proposal_reason
            )
            select ?,?,?,?,?,?,?
             where exists(
               select 1 from patient_duplicate_reviews r
                join patient_records s on s.tenant_id=r.tenant_id and s.facility_id=r.facility_id
                  and s.id=? and s.record_status='ACTIVE'
                join patient_records m on m.tenant_id=r.tenant_id and m.facility_id=r.facility_id
                  and m.id=? and m.record_status='ACTIVE'
               where r.tenant_id=? and r.facility_id=? and r.id=? and r.status='CONFIRMED_DUPLICATE'
                 and ((r.candidate_patient_id=? and r.possible_match_patient_id=?)
                   or (r.candidate_patient_id=? and r.possible_match_patient_id=?))
             )
            returning id
            """,UUID.class,tenant,facilityId,reviewId,survivorId,sourceId,actor,reason.trim(),
            survivorId,sourceId,tenant,facilityId,reviewId,survivorId,sourceId,sourceId,survivorId);
        audit.record("patient.merge.proposed","patient_merge_request",requestId.toString(),
            AuditEventService.Outcome.SUCCESS,"INDEPENDENT_APPROVAL_REQUIRED",null,facilityId,
            Map.of("surviving_patient_id",survivorId.toString(),"merged_patient_id",sourceId.toString()));
        return requestId;
    }

    @Transactional
    public void approveMerge(UUID facilityId, UUID requestId, String reason) {
        require(facilityId,"patient.duplicate.merge.approve");
        if(!StringUtils.hasText(reason) || reason.trim().length()<10)
            throw new IllegalArgumentException("A detailed approval reason is required");
        UUID tenant=tenant(), actor=actor(tenant);
        Integer changed=jdbc.update("""
            update patient_merge_requests
               set status='APPROVED',approved_by=?,approval_reason=?,approved_at=now(),updated_at=now()
             where tenant_id=? and facility_id=? and id=? and status='PENDING_APPROVAL'
               and proposed_by<>?
            """,actor,reason.trim(),tenant,facilityId,requestId,actor);
        if(changed!=1) throw new AccessDeniedException("Merge request is unavailable or approval must be performed by a different user");
        audit.record("patient.merge.approved","patient_merge_request",requestId.toString(),
            AuditEventService.Outcome.SUCCESS,"INDEPENDENT_APPROVAL",null,facilityId,Map.of("independent_approval",true));
    }

    @Transactional
    public void rejectMerge(UUID facilityId, UUID requestId, String reason) {
        require(facilityId,"patient.duplicate.merge.approve");
        if(!StringUtils.hasText(reason) || reason.trim().length()<10)
            throw new IllegalArgumentException("A detailed rejection reason is required");
        UUID tenant=tenant(), actor=actor(tenant);
        Integer changed=jdbc.update("""
            update patient_merge_requests
               set status='REJECTED',approved_by=?,approval_reason=?,approved_at=now(),updated_at=now()
             where tenant_id=? and facility_id=? and id=? and status='PENDING_APPROVAL'
               and proposed_by<>?
            """,actor,reason.trim(),tenant,facilityId,requestId,actor);
        if(changed!=1) throw new AccessDeniedException("Merge request is unavailable or rejection must be performed by a different user");
        audit.record("patient.merge.rejected","patient_merge_request",requestId.toString(),
            AuditEventService.Outcome.SUCCESS,"INDEPENDENT_REJECTION",null,facilityId,Map.of("independent_decision",true));
    }

    @Transactional
    public MergeResult executeMerge(UUID facilityId, UUID requestId) {
        require(facilityId,"patient.duplicate.merge.approve");
        UUID tenant=tenant(), executor=actor(tenant);
        var request=jdbc.query("""
            select id,duplicate_review_id,surviving_patient_id,merged_patient_id,proposed_by,approved_by,proposal_reason
              from patient_merge_requests
             where tenant_id=? and facility_id=? and id=? and status='APPROVED'
             for update
            """,rs -> rs.next()?new MergeRequest(rs.getObject("id",UUID.class),
                rs.getObject("duplicate_review_id",UUID.class),rs.getObject("surviving_patient_id",UUID.class),
                rs.getObject("merged_patient_id",UUID.class),rs.getObject("proposed_by",UUID.class),
                rs.getObject("approved_by",UUID.class),rs.getString("proposal_reason")):null,
            tenant,facilityId,requestId);
        if(request==null) throw new IllegalStateException("Only an approved merge request can be executed");
        if(request.proposer().equals(executor) || request.approver().equals(executor)) throw new AccessDeniedException("Merge execution must be performed by a third authorized user, separate from proposer and approver");

        // Lock in deterministic UUID order to prevent deadlocks between concurrent merges.
        UUID first=request.survivor().compareTo(request.source())<0?request.survivor():request.source();
        UUID second=first.equals(request.survivor())?request.source():request.survivor();
        var states=jdbc.query("""
            select id,record_status,medical_record_number
              from patient_records
             where tenant_id=? and facility_id=? and id in (?,?)
             order by id for update
            """,(rs)->{
                Map<UUID,PatientState> values=new LinkedHashMap<>();
                while(rs.next()) values.put(rs.getObject("id",UUID.class),
                    new PatientState(rs.getString("record_status"),rs.getString("medical_record_number")));
                return values;
            },tenant,facilityId,first,second);
        PatientState survivor=states.get(request.survivor()), source=states.get(request.source());
        if(survivor==null || source==null || !"ACTIVE".equals(survivor.status()) || !"ACTIVE".equals(source.status()))
            throw new IllegalStateException("Both patient records must still be active in the same facility");
        java.util.List<UUID> activeAccess=jdbc.queryForList("""
            select patient_id from patient_facility_access
             where tenant_id=? and facility_id=? and patient_id in (?,?)
               and access_status='ACTIVE'
             order by patient_id for update
            """,UUID.class,tenant,facilityId,request.survivor(),request.source());
        if(activeAccess.size()!=2)
            throw new IllegalStateException("Both patient records must retain active access at the merge facility");

        Boolean identifierConflict=jdbc.queryForObject("""
            select exists(
              select 1 from patient_identifiers a
              join patient_identifiers b on b.tenant_id=a.tenant_id
                and b.assigning_authority=a.assigning_authority
                and b.identifier_type=a.identifier_type and b.normalized_value=a.normalized_value
              where a.tenant_id=? and a.patient_id=? and b.patient_id<>a.patient_id
            )
            """,Boolean.class,tenant,request.source());
        if(Boolean.TRUE.equals(identifierConflict))
            throw new IllegalStateException("Identifier collision detected. Resolve identifier ownership before merging.");

        // Transfer identity identifiers and active operational links. Consent,
        // signed clinical notes, payment ledger rows and merge provenance are not rewritten.
        int identifiers=jdbc.update("update patient_identifiers set patient_id=? where tenant_id=? and patient_id=?",
            request.survivor(),tenant,request.source());
        int relationshipsRetained=jdbc.queryForObject("""
            select count(*) from patient_relationships
             where tenant_id=? and facility_id=? and (patient_id=? or related_patient_id=?)
            """,Integer.class,tenant,facilityId,request.source(),request.source());
        int appointments=moveWithProvenance("appointments","APPOINTMENT",request,tenant,facilityId);
        int queues=moveWithProvenance("queue_tickets","QUEUE_TICKET",request,tenant,facilityId);
        int triage=moveWithProvenance("triage_observations","TRIAGE_OBSERVATION",request,tenant,facilityId);
        int encounters=moveWithProvenance("encounters","ENCOUNTER",request,tenant,facilityId);
        int orders=moveWithProvenance("clinical_orders","CLINICAL_ORDER",request,tenant,facilityId);
        // Invoices are financial source documents. Retain every invoice against its
        // original patient identity; issued-invoice immutability is also enforced
        // by V26/V27. Resolve the identity through the MERGED source record.
        int invoicesRetained=jdbc.queryForObject("""
            select count(*) from invoices where tenant_id=? and facility_id=? and patient_id=?
            """,Integer.class,tenant,facilityId,request.source());
        int followups=moveWithProvenance("follow_up_tasks","FOLLOW_UP_TASK",request,tenant,facilityId);

        UUID historyId=jdbc.queryForObject("""
            insert into patient_merge_history(
              tenant_id,facility_id,surviving_patient_id,merged_patient_id,reason,approved_by,executed_by,provenance
            ) values(?,?,?,?,?,?,?,?::jsonb) returning id
            """,UUID.class,tenant,facilityId,request.survivor(),request.source(),request.reason(),
            request.approver(),executor,"{\"method\":\"approved_transactional_reparent\",\"identifiers\":"+identifiers+
              ",\"relationships_retained_for_reverification\":"+relationshipsRetained+
              ",\"appointments\":"+appointments+",\"queue_tickets\":"+queues+",\"triage\":"+triage+
              ",\"encounters\":"+encounters+",\"clinical_orders\":"+orders+",\"invoices_retained_for_financial_provenance\":"+invoicesRetained+
              ",\"follow_up_tasks\":"+followups+"}");
        // Retain the access row for historical FKs and audit provenance, but
        // revoke live access to the source identity before marking it merged.
        jdbc.update("""
            update patient_facility_access
               set access_status='REVOKED',revoked_by=?,revoked_at=now()
             where tenant_id=? and facility_id=? and patient_id=? and access_status='ACTIVE'
            """,executor,tenant,facilityId,request.source());
        jdbc.update("""
            update patient_records set record_status='MERGED',merged_into_patient_id=?,updated_at=now()
             where tenant_id=? and facility_id=? and id=? and record_status='ACTIVE'
            """,request.survivor(),tenant,facilityId,request.source());
        jdbc.update("""
            update patient_merge_requests set status='EXECUTED',executed_at=now(),merge_history_id=?,updated_at=now()
             where tenant_id=? and facility_id=? and id=? and status='APPROVED'
            """,historyId,tenant,facilityId,requestId);
        jdbc.update("""
            update patient_duplicate_reviews set approved_by=?,approved_at=now(),merge_executed_at=now(),merge_history_id=?
             where tenant_id=? and facility_id=? and id=?
            """,request.approver(),historyId,tenant,facilityId,request.reviewId());
        audit.record("patient.merge.executed","patient_merge_history",historyId.toString(),
            AuditEventService.Outcome.SUCCESS,"ATOMIC_MERGE",null,facilityId,
            Map.of("surviving_patient_id",request.survivor().toString(),"merged_patient_id",request.source().toString()));
        return new MergeResult(historyId,request.survivor(),request.source(),identifiers,appointments,encounters,invoicesRetained);
    }


    private int moveWithProvenance(String table, String resourceType, MergeRequest request,
                                   UUID tenant, UUID facilityId) {
        if (!java.util.Set.of("appointments","queue_tickets","triage_observations",
            "encounters","clinical_orders","follow_up_tasks").contains(table)) {
            throw new IllegalArgumentException("Unsupported patient-linked resource");
        }
        String captureSql = "insert into patient_merge_record_provenance(" +
            "tenant_id,facility_id,merge_request_id,resource_type,resource_id,original_patient_id,surviving_patient_id) " +
            "select tenant_id,facility_id,?,?,id,patient_id,? from " + table +
            " where tenant_id=? and facility_id=? and patient_id=? " +
            "on conflict(tenant_id,facility_id,merge_request_id,resource_type,resource_id) do nothing";
        jdbc.update(captureSql, request.id(), resourceType, request.survivor(),
            tenant, facilityId, request.source());
        return jdbc.update("update " + table +
            " set patient_id=? where tenant_id=? and facility_id=? and patient_id=?",
            request.survivor(), tenant, facilityId, request.source());
    }

    private void require(UUID facility,String permission){
        if(TenantContext.getTenantId()==null) throw new IllegalStateException("Tenant context is required");
        if(!authorization.hasPermission(facility,permission)) throw new AccessDeniedException("Permission denied");
    }
    private UUID tenant(){UUID id=TenantContext.getTenantId();if(id==null)throw new IllegalStateException("Tenant context is required");return id;}
    private UUID actor(UUID tenant){
        Authentication auth=SecurityContextHolder.getContext().getAuthentication();
        if(!(auth instanceof JwtAuthenticationToken jwt)) throw new IllegalStateException("Authenticated OIDC identity is required");
        return jdbc.queryForObject("""
          select u.id from app_users u join tenant_memberships m on m.user_id=u.id
           where m.tenant_id=? and m.membership_status='ACTIVE' and u.status='ACTIVE'
             and u.identity_issuer=? and u.identity_subject=?
          """,UUID.class,tenant,jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject());
    }
    private record MergeRequest(UUID id,UUID reviewId,UUID survivor,UUID source,UUID proposer,UUID approver,String reason){}
    private record PatientState(String status,String mrn){}
    public record MergeResult(UUID historyId,UUID survivingPatientId,UUID mergedPatientId,
        int identifiersMoved,int appointmentsMoved,int encountersMoved,int invoicesRetainedForFinancialProvenance){}
}
