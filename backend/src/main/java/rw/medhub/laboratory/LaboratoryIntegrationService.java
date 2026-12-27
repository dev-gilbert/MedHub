package rw.medhub.laboratory;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;

/**
 * Canonical analyzer intake boundary. Device-specific adapters normalize vendor messages
 * into this DTO. Incoming values are quarantined and never become verified clinical results.
 */
@Service
public class LaboratoryIntegrationService {
    private final JdbcTemplate db;
    private final MedHubAuthorization auth;
    private final AuditEventService audit;

    public LaboratoryIntegrationService(JdbcTemplate db, MedHubAuthorization auth, AuditEventService audit) {
        this.db=db; this.auth=auth; this.audit=audit;
    }

    private UUID scope(UUID facility,String permission) {
        UUID tenant=TenantContext.getTenantId();
        if(tenant==null || !auth.hasPermission(facility,permission))
            throw new AccessDeniedException("Permission denied");
        return tenant;
    }

    private UUID actor(UUID tenant) {
        var authentication=SecurityContextHolder.getContext().getAuthentication();
        if(!(authentication instanceof JwtAuthenticationToken jwt) || jwt.getToken().getIssuer()==null)
            throw new AccessDeniedException("Authenticated identity required");
        return db.queryForObject("""
            select u.id from app_users u join tenant_memberships m on m.user_id=u.id
            where m.tenant_id=? and m.membership_status='ACTIVE' and u.status='ACTIVE'
              and u.identity_issuer=? and u.identity_subject=?
            """,UUID.class,tenant,jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject());
    }

    private static String required(String value,String field) {
        if(!StringUtils.hasText(value)) throw new IllegalArgumentException(field+" is required");
        return value.trim();
    }

    @Transactional
    public UUID registerAdapter(UUID facility,String code,String displayName) {
        UUID tenant=scope(facility,"lab.integration.manage"),user=actor(tenant);
        return db.queryForObject("""
            insert into lab_analyzer_adapters(tenant_id,facility_id,adapter_code,display_name,created_by)
            values(?,?,?,?,?) returning id
            """,UUID.class,tenant,facility,required(code,"Adapter code").toUpperCase(),required(displayName,"Display name"),user);
    }

    @Transactional
    public UUID mapCode(UUID facility,UUID adapterId,String externalCode,UUID catalogVersionId) {
        UUID tenant=scope(facility,"lab.integration.manage"),user=actor(tenant);
        return db.queryForObject("""
            insert into lab_analyzer_code_mappings(tenant_id,facility_id,adapter_id,external_test_code,catalog_version_id,created_by)
            values(?,?,?,?,?,?) returning id
            """,UUID.class,tenant,facility,adapterId,required(externalCode,"External test code"),catalogVersionId,user);
    }

    @Transactional
    public UUID ingest(UUID facility,AnalyzerMessage message) {
        UUID tenant=scope(facility,"lab.enter");
        String externalId=required(message.externalMessageId(),"External message ID");
        String specimen=required(message.specimenReference(),"Specimen reference");
        String code=required(message.externalTestCode(),"External test code");
        String value=required(message.resultValue(),"Result value");
        Map<String,Object> adapter=db.queryForMap("""
            select status from lab_analyzer_adapters
            where tenant_id=? and facility_id=? and id=?
            """,tenant,facility,message.adapterId());
        if(!"ENABLED".equals(adapter.get("status"))) throw new IllegalArgumentException("Analyzer adapter is disabled");
        List<Map<String,Object>> mappings=db.queryForList("""
            select m.catalog_version_id,v.result_type,v.unit
            from lab_analyzer_code_mappings m
            join lab_test_catalog_versions v on v.tenant_id=m.tenant_id and v.facility_id=m.facility_id
              and v.id=m.catalog_version_id
            where m.tenant_id=? and m.facility_id=? and m.adapter_id=? and m.external_test_code=?
              and v.status='APPROVED'
            """,tenant,facility,message.adapterId(),code);
        UUID catalogVersion=mappings.isEmpty()?null:(UUID)mappings.get(0).get("catalog_version_id");
        UUID caseId=null;
        if(catalogVersion!=null) {
            List<UUID> cases=db.query("""
                select c.id from lab_cases c
                where c.tenant_id=? and c.facility_id=? and c.specimen_reference=?
                  and c.catalog_version_id=? and c.status='RECEIVED'
                """,(rs,n)->rs.getObject(1,UUID.class),tenant,facility,specimen,catalogVersion);
            if(cases.size()==1) caseId=cases.get(0);
        }
        String status=caseId==null?"REVIEW_REQUIRED":"READY_FOR_REVIEW";
        List<UUID> inserted=db.query("""
            insert into lab_analyzer_messages(tenant_id,facility_id,adapter_id,external_message_id,
              specimen_reference,external_test_code,result_value,result_unit,observed_at,case_id,catalog_version_id,status)
            values(?,?,?,?,?,?,?,?,?,?,?,?)
            on conflict(tenant_id,facility_id,adapter_id,external_message_id) do nothing
            returning id
            """,(rs,n)->rs.getObject(1,UUID.class),tenant,facility,message.adapterId(),externalId,specimen,code,value,
            message.resultUnit(),message.observedAt(),caseId,catalogVersion,status);
        UUID id=inserted.isEmpty()?db.queryForObject("""
            select id from lab_analyzer_messages
            where tenant_id=? and facility_id=? and adapter_id=? and external_message_id=?
            """,UUID.class,tenant,facility,message.adapterId(),externalId):inserted.get(0);
        audit.record("lab.analyzer.message.received","lab_analyzer_message",id.toString(),
            AuditEventService.Outcome.SUCCESS,"LAB_ANALYZER_INTAKE",null,facility,
            Map.of("adapterId",message.adapterId().toString(),"status",status));
        return id;
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> reviewQueue(UUID facility) {
        UUID tenant=scope(facility,"lab.read");
        return db.queryForList("""
            select m.id,m.adapter_id,a.adapter_code,m.external_message_id,m.specimen_reference,
              m.external_test_code,m.result_value,m.result_unit,m.observed_at,m.case_id,
              m.catalog_version_id,m.status,m.received_at
            from lab_analyzer_messages m
            join lab_analyzer_adapters a on a.tenant_id=m.tenant_id and a.facility_id=m.facility_id and a.id=m.adapter_id
            where m.tenant_id=? and m.facility_id=? and m.status in ('REVIEW_REQUIRED','READY_FOR_REVIEW')
            order by m.received_at,m.id
            """,tenant,facility);
    }

    @Transactional
    public void decide(UUID facility,UUID messageId,boolean accept,String note) {
        UUID tenant=scope(facility,"lab.verify"),user=actor(tenant);
        String reason=required(note,"Review note");
        if(reason.length()<5) throw new IllegalArgumentException("Review note must contain at least five characters");
        Map<String,Object> row=db.queryForMap("""
            select status,case_id,catalog_version_id from lab_analyzer_messages
            where tenant_id=? and facility_id=? and id=? for update
            """,tenant,facility,messageId);
        if(!List.of("REVIEW_REQUIRED","READY_FOR_REVIEW").contains(row.get("status")))
            throw new IllegalArgumentException("Analyzer message has already been reviewed");
        if(accept && (row.get("case_id")==null || row.get("catalog_version_id")==null))
            throw new IllegalArgumentException("Message must match exactly one received specimen and approved test before acceptance");
        db.update("""
            update lab_analyzer_messages set status=?,review_note=?,reviewed_by=?,reviewed_at=now()
            where tenant_id=? and facility_id=? and id=?
            """,accept?"ACCEPTED":"REJECTED",reason,user,tenant,facility,messageId);
        audit.record("lab.analyzer.message."+ (accept?"accepted":"rejected"),"lab_analyzer_message",
            messageId.toString(),AuditEventService.Outcome.SUCCESS,"LAB_ANALYZER_REVIEW",null,facility,Map.of());
    }

    public record AnalyzerMessage(UUID adapterId,String externalMessageId,String specimenReference,
        String externalTestCode,String resultValue,String resultUnit,OffsetDateTime observedAt) {}
}
