package rw.medhub.reporting;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.*;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import rw.medhub.patient.PatientGovernanceService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

/** Minimum-necessary CSV exports stored outside the web root and served only after authorization. */
@Service
public class AuditedReportExportService {
    private static final long MAX_EXPORT_BYTES=64L*1024L*1024L;
    private static final Map<String,String> PATIENT_COLUMNS=Map.of(
        "MRN","p.medical_record_number",
        "GIVEN_NAME","p.given_name",
        "FAMILY_NAME","p.family_name",
        "DATE_OF_BIRTH","p.date_of_birth",
        "PHONE","p.phone",
        "RECORD_STATUS","p.record_status");
    private final JdbcTemplate jdbc;
    private final MedHubAuthorization authorization;
    private final AuditEventService audit;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;
    private final PatientGovernanceService consent;
    private final Path storageRoot;

    public AuditedReportExportService(JdbcTemplate jdbc,MedHubAuthorization authorization,AuditEventService audit,
        com.fasterxml.jackson.databind.ObjectMapper mapper,PatientGovernanceService consent,
        @Value("${medhub.exports.storage-directory:/var/lib/medhub/private-exports}") String storageDirectory){
        this.jdbc=jdbc;this.authorization=authorization;this.audit=audit;this.mapper=mapper;this.consent=consent;
        this.storageRoot=Path.of(storageDirectory).toAbsolutePath().normalize();
    }

    @Transactional
    public ExportReceipt request(UUID facilityId,ExportRequest input){
        return generate(facilityId,input,false);
    }

    @Transactional
    public ExportReceipt requestSecondaryUse(UUID facilityId,ExportRequest input){
        return generate(facilityId,input,true);
    }

    private ExportReceipt generate(UUID facilityId,ExportRequest input,boolean secondaryUse){
        require(facilityId,secondaryUse?"report.export.secondary-use":"report.export.request");
        if(!"PATIENT_DIRECTORY".equals(input.reportType())) throw new IllegalArgumentException("Unsupported report type");
        if(!"CSV".equals(input.format())) throw new IllegalArgumentException("Only CSV exports are enabled in this release");
        if(!StringUtils.hasText(input.purpose()) || input.purpose().trim().length()<10)
            throw new IllegalArgumentException("A specific report purpose of at least ten characters is required");
        if(input.columns()==null || input.columns().isEmpty() || input.columns().size()>PATIENT_COLUMNS.size()
            || !PATIENT_COLUMNS.keySet().containsAll(input.columns()) || new HashSet<>(input.columns()).size()!=input.columns().size())
            throw new IllegalArgumentException("Requested columns must be unique allowlisted patient-directory fields");
        Map<String,Object> filters=input.filters()==null?Map.of():input.filters();
        if(!Set.of("recordStatus").containsAll(filters.keySet()))
            throw new IllegalArgumentException("Unsupported patient-directory filter");
        Object status=filters.get("recordStatus");
        if(status!=null && !Set.of("ACTIVE","MERGED","INACTIVE","DECEASED").contains(status.toString()))
            throw new IllegalArgumentException("Unsupported record status filter");
        UUID tenant=tenant(),actor=actor(tenant),exportId=UUID.randomUUID();
        cleanupExpiredExports(tenant,facilityId);
        String filtersJson;
        try{filtersJson=mapper.writeValueAsString(filters);}catch(Exception e){throw new IllegalArgumentException("Invalid export filters",e);}
        String policyVersion=secondaryUse?"research-export-v1":"patient-directory-v1";
        String processingPurpose=secondaryUse?"RESEARCH":"OPERATIONAL";
        jdbc.update("""
          insert into report_export_requests(
            id,tenant_id,facility_id,requested_by,report_type,purpose,requested_format,filters,allowed_columns,
            policy_version,processing_purpose_code
          ) values(?,?,?,?,?,?, 'CSV',?::jsonb,?,?,?)
          """,exportId,tenant,facilityId,actor,input.reportType(),input.purpose().trim(),filtersJson,
            input.columns().toArray(String[]::new),policyVersion,processingPurpose);
        Path written=null;
        try{
            List<String> selected=input.columns();
            String projection=selected.stream().map(k->PATIENT_COLUMNS.get(k)+" as "+k).collect(java.util.stream.Collectors.joining(","));
            String recordStatus=status==null?"ACTIVE":status.toString();
            String lockClause=secondaryUse?" for share of p,a":"";
            String sql="select p.id,"+projection+" from patient_records p join patient_facility_access a "+
                "on a.tenant_id=p.tenant_id and a.patient_id=p.id and a.facility_id=? and a.access_status='ACTIVE' "+
                "where p.tenant_id=? and p.record_status=? order by p.id limit 50001"+lockClause;
            String requiredScope=mapper.writeValueAsString(Map.of("dataset","PATIENT_DIRECTORY","columns",selected));
            List<String> lines=new ArrayList<>();
            lines.add(selected.stream().map(AuditedReportExportService::csv).collect(java.util.stream.Collectors.joining(",")));
            Object[] args=new Object[]{facilityId,tenant,recordStatus};
            List<Map<String,Object>> rows=jdbc.queryForList(sql,args);
            if(rows.size()>50000) throw new IllegalStateException("Export exceeds the 50,000-row safety limit");
            for(Map<String,Object> row:rows) {
                UUID patientId=(UUID)row.get("patient_id");
                if(secondaryUse) {
                    consent.requireProcessingConsent(facilityId,patientId,"DATA_PROCESSING","RESEARCH",
                        policyVersion,requiredScope);
                    jdbc.update("""
                        insert into report_export_consent_subjects(tenant_id,facility_id,export_id,patient_id,policy_version,required_scope)
                        values(?,?,?,?,?,?::jsonb)
                        """,tenant,facilityId,exportId,patientId,policyVersion,requiredScope);
                }
                List<String> cells=new ArrayList<>();
                for(String column:selected) {
                    Object value=row.get(column.toLowerCase(Locale.ROOT));
                    cells.add(csv(value==null?null:value.toString()));
                }
                lines.add(String.join(",",cells));
            }
            byte[] bytes=(String.join("\r\n",lines)+"\r\n").getBytes(StandardCharsets.UTF_8);
            String checksum=sha256(bytes);
            Path directory=storageRoot.resolve(tenant.toString()).resolve(facilityId.toString()).normalize();
            if(!directory.startsWith(storageRoot)) throw new IllegalStateException("Invalid private export path");
            Files.createDirectories(directory);
            Path target=directory.resolve(exportId+".csv");
            Path temp=Files.createTempFile(directory,".export-",".tmp");
            try{
                Files.write(temp,bytes,StandardOpenOption.TRUNCATE_EXISTING);
                try{Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE);}
                catch(AtomicMoveNotSupportedException e){Files.move(temp,target);}
            }finally{Files.deleteIfExists(temp);}
            written=target;
            String objectKey=tenant+"/"+facilityId+"/"+exportId+".csv";
            if(TransactionSynchronizationManager.isSynchronizationActive()){
                Path rollbackCleanupTarget=target;
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                    @Override public void afterCompletion(int status){
                        if(status!=STATUS_COMMITTED){
                            try{Files.deleteIfExists(rollbackCleanupTarget);}catch(IOException ignored){}
                        }
                    }
                });
            }
            OffsetDateTime expires=OffsetDateTime.now().plusHours(24);
            jdbc.update("""
              update report_export_requests set status='READY',row_count=?,object_key=?,checksum_sha256=?,
                generated_at=now(),expires_at=?,updated_at=now()
               where tenant_id=? and facility_id=? and id=? and status='REQUESTED'
              """,lines.size()-1,objectKey,checksum,expires,tenant,facilityId,exportId);
            audit.record("report.export.generated","report_export",exportId.toString(),AuditEventService.Outcome.SUCCESS,
                "MINIMUM_NECESSARY_CSV",null,facilityId,Map.of("row_count",lines.size()-1,"column_count",selected.size(),
                    "processing_purpose",processingPurpose));
            return new ExportReceipt(exportId,"READY",lines.size()-1,expires,selected);
        }catch(Exception e){
            if(written!=null) try{Files.deleteIfExists(written);}catch(IOException ignored){}
            if(e instanceof AccessDeniedException denied) throw denied;
            if(e instanceof org.springframework.dao.DataAccessException dataAccess) throw dataAccess;
            jdbc.update("update report_export_requests set status='FAILED',failure_code='GENERATION_FAILED',updated_at=now() where tenant_id=? and id=?",
                tenant,exportId);
            audit.record("report.export.generation.failed","report_export",exportId.toString(),
                AuditEventService.Outcome.FAILURE,"GENERATION_FAILED",null,facilityId,Map.of());
            return new ExportReceipt(exportId,"FAILED",0,null,input.columns());
        }
    }

    @Transactional
    public DownloadDecision authorizeDownload(UUID facilityId,UUID exportId){
        require(facilityId,"report.export.download");
        UUID tenant=tenant(),actor=actor(tenant);
        var row=jdbc.query("""
          select object_key,checksum_sha256,expires_at,status,requested_by,processing_purpose_code,policy_version
            from report_export_requests where tenant_id=? and facility_id=? and id=? for update
          """,rs->rs.next()?new ExportRow(rs.getString("object_key"),rs.getString("checksum_sha256"),
            rs.getObject("expires_at",OffsetDateTime.class),rs.getString("status"),rs.getObject("requested_by",UUID.class),
            rs.getString("processing_purpose_code"),rs.getString("policy_version")):null,
          tenant,facilityId,exportId);
        if(row==null) throw new IllegalArgumentException("Export was not found");
        if(!"READY".equals(row.status())) throw new IllegalStateException("Export is not available for download");
        if(row.expiresAt()==null || !row.expiresAt().isAfter(OffsetDateTime.now())){
            jdbc.update("update report_export_requests set status='EXPIRED',updated_at=now() where tenant_id=? and id=?",tenant,exportId);
            deletePrivateObjectAfterCommit(row.objectKey());
            downloadEvent(tenant,facilityId,exportId,actor,"EXPIRED","EXPORT_EXPIRED");
            audit.record("report.export.download.expired","report_export",exportId.toString(),AuditEventService.Outcome.DENIED,
                "EXPORT_EXPIRED",null,facilityId,Map.of());
            return new DownloadDecision(null,"EXPORT_EXPIRED");
        }
        if("RESEARCH".equals(row.processingPurposeCode())) {
            try {
                List<Map<String,Object>> subjects=jdbc.queryForList("""
                    select patient_id,required_scope,policy_version from report_export_consent_subjects
                    where tenant_id=? and facility_id=? and export_id=? order by patient_id
                    """,tenant,facilityId,exportId);
                for(Map<String,Object> subject:subjects) {
                    UUID patientId=(UUID)subject.get("patient_id");
                    List<UUID> accessStillActive=jdbc.queryForList("""
                        select a.patient_id from patient_facility_access a
                        join patient_records p on p.tenant_id=a.tenant_id and p.id=a.patient_id
                        where a.tenant_id=? and a.facility_id=? and a.patient_id=?
                          and a.access_status='ACTIVE' and p.record_status<>'MERGED'
                        for share of a,p
                        """,UUID.class,tenant,facilityId,patientId);
                    if(accessStillActive.isEmpty())
                        throw new AccessDeniedException("Patient facility access is no longer active for this export");
                    consent.requireProcessingConsent(facilityId,patientId,
                        "DATA_PROCESSING","RESEARCH",String.valueOf(subject.get("policy_version")),subject.get("required_scope").toString());
                }
            } catch(AccessDeniedException denied) {
                jdbc.update("update report_export_requests set status='REVOKED',failure_code='CONSENT_REVOKED',updated_at=now() where tenant_id=? and facility_id=? and id=?",
                    tenant,facilityId,exportId);
                deletePrivateObjectAfterCommit(row.objectKey());
                downloadEvent(tenant,facilityId,exportId,actor,"REVOKED","CONSENT_REVOKED");
                audit.record("report.export.download.revoked","report_export",exportId.toString(),
                    AuditEventService.Outcome.DENIED,"CONSENT_REVOKED",null,facilityId,Map.of());
                return new DownloadDecision(null,"CONSENT_REVOKED");
            }
        }
        Path path=storageRoot.resolve(row.objectKey()).normalize();
        if(!path.startsWith(storageRoot) || !Files.isRegularFile(path)){
            downloadEvent(tenant,facilityId,exportId,actor,"FAILURE","OBJECT_UNAVAILABLE");
            return new DownloadDecision(null,"OBJECT_UNAVAILABLE");
        }
        final byte[] verifiedBytes;
        try{
            verifiedBytes=Files.readAllBytes(path);
            if(verifiedBytes.length>MAX_EXPORT_BYTES){
                downloadEvent(tenant,facilityId,exportId,actor,"FAILURE","OBJECT_TOO_LARGE");
                return new DownloadDecision(null,"OBJECT_TOO_LARGE");
            }
            if(!MessageDigest.isEqual(row.checksum().getBytes(StandardCharsets.US_ASCII),
                sha256(verifiedBytes).getBytes(StandardCharsets.US_ASCII))){
                downloadEvent(tenant,facilityId,exportId,actor,"FAILURE","CHECKSUM_MISMATCH");
                audit.record("report.export.download.integrity_failure","report_export",exportId.toString(),
                    AuditEventService.Outcome.FAILURE,"CHECKSUM_MISMATCH",null,facilityId,Map.of());
                return new DownloadDecision(null,"CHECKSUM_MISMATCH");
            }
        }catch(IOException e){
            downloadEvent(tenant,facilityId,exportId,actor,"FAILURE","OBJECT_READ_FAILURE");
            return new DownloadDecision(null,"OBJECT_READ_FAILURE");
        }
        downloadEvent(tenant,facilityId,exportId,actor,"SUCCESS","AUTHORIZED_DOWNLOAD");
        audit.record("report.export.downloaded","report_export",exportId.toString(),AuditEventService.Outcome.SUCCESS,
            "AUTHORIZED_DOWNLOAD",null,facilityId,Map.of("requested_by",row.requestedBy().toString()));
        // Return the exact bytes whose checksum was verified. Streaming a path after
        // the transaction ends would create a replace/delete time-of-check race.
        return new DownloadDecision(new DownloadFile(verifiedBytes,"medhub-"+exportId+".csv"),null);
    }

    private void cleanupExpiredExports(UUID tenant,UUID facility){
        List<String> keys=jdbc.queryForList("""
          select object_key from report_export_requests
           where tenant_id=? and facility_id=? and status in ('READY','EXPIRED') and expires_at<=now() and object_key is not null
          """,String.class,tenant,facility);
        for(String key:keys) deletePrivateObjectAfterCommit(key);
        if(!keys.isEmpty()) jdbc.update("""
          update report_export_requests set status='EXPIRED',updated_at=now()
           where tenant_id=? and facility_id=? and status='READY' and expires_at<=now()
          """,tenant,facility);
    }
    private void deletePrivateObjectAfterCommit(String objectKey){
        if(objectKey==null) return;
        if(TransactionSynchronizationManager.isSynchronizationActive()){
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void afterCommit(){deletePrivateObject(objectKey);}
            });
        }else deletePrivateObject(objectKey);
    }
    private void deletePrivateObject(String objectKey){
        if(objectKey==null) return;
        Path path=storageRoot.resolve(objectKey).normalize();
        if(!path.startsWith(storageRoot)) throw new IllegalStateException("Invalid private export object path");
        try{Files.deleteIfExists(path);}catch(IOException e){throw new IllegalStateException("Expired private export could not be deleted",e);}
    }

    private void downloadEvent(UUID tenant,UUID facility,UUID export,UUID actor,String outcome,String reason){
        jdbc.update("""
          insert into report_export_download_events(tenant_id,facility_id,export_id,downloaded_by,outcome,reason_code)
          values(?,?,?,?,?,?)
          """,tenant,facility,export,actor,outcome,reason);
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
    private static String csv(String raw){
        String value=raw==null?"":raw;
        String leading=value.stripLeading();
        if(!leading.isEmpty() && "=+-@".indexOf(leading.charAt(0))>=0) value="'"+value;
        return "\""+value.replace("\"","\"\"")+"\"";
    }
    private static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public record ExportRequest(String reportType,String purpose,String format,List<String> columns,Map<String,Object> filters){}
    public record ExportReceipt(UUID id,String status,long rowCount,OffsetDateTime expiresAt,List<String> columns){}
    public record DownloadFile(byte[] bytes,String fileName){}
    public record DownloadDecision(DownloadFile file,String errorCode){}
    private record ExportRow(String objectKey,String checksum,OffsetDateTime expiresAt,String status,UUID requestedBy,String processingPurposeCode,String policyVersion){}
}
