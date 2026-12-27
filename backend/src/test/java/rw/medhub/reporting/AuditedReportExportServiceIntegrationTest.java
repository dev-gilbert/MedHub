package rw.medhub.reporting;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class AuditedReportExportServiceIntegrationTest {
    private static final Path EXPORT_DIR=createExportDirectory();
    @DynamicPropertySource static void exportProperties(DynamicPropertyRegistry registry){
        registry.add("medhub.exports.storage-directory",()->EXPORT_DIR.toString());
    }
    @Autowired AuditedReportExportService exports;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean MedHubAuthorization authorization;

    @AfterEach void clear(){TenantContext.clear();SecurityContextHolder.clearContext();}
    @AfterAll static void cleanup() throws Exception {
        if(Files.exists(EXPORT_DIR)) try(var paths=Files.walk(EXPORT_DIR)){
            paths.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(Exception ignored){}});
        }
    }

    @Test void patientCsvIsGeneratedPrivatelyChecksumVerifiedAndDownloadAudited() throws Exception {
        when(authorization.hasPermission(any(),anyString())).thenReturn(true);
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID(),patient=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try{
            tx.executeWithoutResult(status->{
                jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                    tenant,"Export service integration","Export service integration");
                jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Export service integration','CLINIC')",
                    facility,tenant,"ESI-"+tenant.toString().substring(0,8));
                jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://export-service.test',?,'ACTIVE')",
                    actor,"exporter-"+actor);
                jdbc.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE')",tenant,actor);
                jdbc.update("""
                  insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,
                    created_by,country_code,preferred_language)
                  values(?,?,?,?,'=2+2','Synthetic',?,'RW','en')
                  """,patient,tenant,facility,"MRN-"+patient,actor);
                jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,access_status,granted_by,grant_reason) values(?,?,?,'ACTIVE',?,'REGISTRATION')",
                    tenant,facility,patient,actor);
                UUID mergedPatient=UUID.randomUUID();
                jdbc.update("""
                  insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,
                    record_status,merged_into_patient_id,created_by,country_code,preferred_language)
                  values(?,?,?,?,'Merged','Source','MERGED',?,?, 'RW','en')
                  """,mergedPatient,tenant,facility,"MRN-"+mergedPatient,patient,actor);
            });
            Jwt jwt=Jwt.withTokenValue("synthetic-export-"+actor).header("alg","none")
                .issuer("https://export-service.test").subject("exporter-"+actor)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
            SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

            var receipt=exports.request(facility,new AuditedReportExportService.ExportRequest(
                "PATIENT_DIRECTORY","Synthetic data export integration verification","CSV",
                List.of("MRN","GIVEN_NAME"),Map.of()));
            assertEquals("READY",receipt.status());
            assertEquals(1,receipt.rowCount());

            var decision=exports.authorizeDownload(facility,receipt.id());
            assertNull(decision.errorCode());
            assertNotNull(decision.file().bytes());
            String csv=new String(decision.file().bytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(csv.contains("\"'=2+2\""),"CSV formula-like values must be neutralized");
            assertTrue(csv.contains("MRN-"+patient));

            Integer downloads=tx.execute(status->jdbc.queryForObject("""
              select count(*) from report_export_download_events
               where tenant_id=? and export_id=? and outcome='SUCCESS'
              """,Integer.class,tenant,receipt.id()));
            assertEquals(1,downloads);

            String objectKey=tx.execute(status->jdbc.queryForObject(
                "select object_key from report_export_requests where tenant_id=? and id=?",String.class,tenant,receipt.id()));
            Files.writeString(EXPORT_DIR.resolve(objectKey),"tampered export content");
            var tampered=exports.authorizeDownload(facility,receipt.id());
            assertEquals("CHECKSUM_MISMATCH",tampered.errorCode());
            Integer failures=tx.execute(status->jdbc.queryForObject("""
              select count(*) from report_export_download_events
               where tenant_id=? and export_id=? and outcome='FAILURE' and reason_code='CHECKSUM_MISMATCH'
              """,Integer.class,tenant,receipt.id()));
            assertEquals(1,failures);

            AtomicReference<AuditedReportExportService.ExportReceipt> rolledBack=new AtomicReference<>();
            assertThrows(IllegalStateException.class,()->tx.executeWithoutResult(status->{
                rolledBack.set(exports.request(facility,new AuditedReportExportService.ExportRequest(
                    "PATIENT_DIRECTORY","Rollback cleanup integration verification","CSV",
                    List.of("MRN"),Map.of())));
                throw new IllegalStateException("Force outer transaction rollback");
            }));
            Path rolledBackFile=EXPORT_DIR.resolve(tenant.toString()).resolve(facility.toString())
                .resolve(rolledBack.get().id()+".csv");
            assertFalse(Files.exists(rolledBackFile),"Filesystem object must be removed when export DB transaction rolls back");
            Integer rolledBackRows=tx.execute(status->jdbc.queryForObject(
                "select count(*) from report_export_requests where tenant_id=? and id=?",
                Integer.class,tenant,rolledBack.get().id()));
            assertEquals(0,rolledBackRows);
        }finally{TenantContext.clear();SecurityContextHolder.clearContext();}
    }


    @Test void secondaryUseExportRequiresPurposeAndFieldScopedCurrentConsent() {
        when(authorization.hasPermission(any(),anyString())).thenReturn(true);
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID(),patient=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try {
            tx.executeWithoutResult(status->{
                jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                    tenant,"Consent export integration","Consent export integration");
                jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Consent export integration','CLINIC')",
                    facility,tenant,"CEI-"+tenant.toString().substring(0,8));
                jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://export-service.test',?,'ACTIVE')",
                    actor,"consent-exporter-"+actor);
                jdbc.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE')",tenant,actor);
                jdbc.update("""
                  insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,
                    record_status,created_by,country_code,preferred_language)
                  values(?,?,?,?,'Research','Consenting','ACTIVE',?,'RW','en')
                  """,patient,tenant,facility,"MRN-"+patient,actor);
                jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,access_status,granted_by,grant_reason) values(?,?,?,'ACTIVE',?,'REGISTRATION')",
                    tenant,facility,patient,actor);
                jdbc.update("""
                  insert into patient_consent_events(tenant_id,facility_id,patient_id,consent_type,purpose_code,status,
                    scope,policy_version,captured_by,capture_method,effective_at)
                  values(?,?,?,'DATA_PROCESSING','RESEARCH','GRANTED',
                    ?::jsonb,'research-export-v1',?,'IN_PERSON',now()-interval '1 second')
                  """,tenant,facility,patient,
                    "{\"dataset\":\"PATIENT_DIRECTORY\",\"columns\":[\"MRN\",\"GIVEN_NAME\"]}",actor);
            });
            TenantContext.setTenantId(tenant);
            Jwt jwt=Jwt.withTokenValue("synthetic-consent-export-"+actor).header("alg","none")
                .issuer("https://export-service.test").subject("consent-exporter-"+actor)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
            SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

            var receipt=exports.requestSecondaryUse(facility,new AuditedReportExportService.ExportRequest(
                "PATIENT_DIRECTORY","Approved synthetic research dataset","CSV",List.of("MRN","GIVEN_NAME"),Map.of()));
            assertEquals("READY",receipt.status());
            assertEquals(1,receipt.rowCount());
            assertEquals(Integer.valueOf(1),tx.execute(status->jdbc.queryForObject(
                "select count(*) from report_export_consent_subjects where tenant_id=? and export_id=?",
                Integer.class,tenant,receipt.id())));
            assertEquals("RESEARCH",tx.execute(status->jdbc.queryForObject(
                "select processing_purpose_code from report_export_requests where tenant_id=? and id=?",
                String.class,tenant,receipt.id())));
            assertEquals("research-export-v1",tx.execute(status->jdbc.queryForObject(
                "select policy_version from report_export_requests where tenant_id=? and id=?",
                String.class,tenant,receipt.id())));

            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->exports.requestSecondaryUse(
                facility,new AuditedReportExportService.ExportRequest("PATIENT_DIRECTORY",
                    "Synthetic research with unconsented phone field","CSV",List.of("MRN","PHONE"),Map.of())));
            Integer deniedRows=tx.execute(status->jdbc.queryForObject(
                "select count(*) from report_export_requests where tenant_id=? and processing_purpose_code='RESEARCH'",
                Integer.class,tenant));
            assertEquals(1,deniedRows,"A denied scope must not leave an export request or private file");

            UUID patientWithoutConsent=UUID.randomUUID();
            tx.executeWithoutResult(status->{
                jdbc.update("""
                  insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,
                    record_status,created_by,country_code,preferred_language)
                  values(?,?,?,?,'Research','NoConsent','ACTIVE',?,'RW','en')
                  """,patientWithoutConsent,tenant,facility,"MRN-"+patientWithoutConsent,actor);
                jdbc.update("""
                  insert into patient_facility_access(tenant_id,facility_id,patient_id,access_status,granted_by,grant_reason)
                  values(?,?,?,'ACTIVE',?,'REGISTRATION')
                  """,tenant,facility,patientWithoutConsent,actor);
            });
            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->exports.requestSecondaryUse(
                facility,new AuditedReportExportService.ExportRequest("PATIENT_DIRECTORY",
                    "Research export includes a patient without consent","CSV",List.of("MRN","GIVEN_NAME"),Map.of())));
            assertEquals(Integer.valueOf(1),tx.execute(status->jdbc.queryForObject(
                "select count(*) from report_export_requests where tenant_id=? and processing_purpose_code='RESEARCH'",
                Integer.class,tenant)),"A partially consented dataset must not be exported");

            tx.executeWithoutResult(status->jdbc.update("""
              insert into patient_consent_events(tenant_id,facility_id,patient_id,consent_type,purpose_code,status,
                scope,policy_version,captured_by,capture_method,effective_at)
              values(?,?,?,'DATA_PROCESSING','RESEARCH','WITHDRAWN',
                ?::jsonb,'research-export-v1',?,'IN_PERSON',now())
              """,tenant,facility,patient,
                "{\"dataset\":\"PATIENT_DIRECTORY\",\"columns\":[\"MRN\",\"GIVEN_NAME\"]}",actor));
            var revokedDownload=exports.authorizeDownload(facility,receipt.id());
            assertEquals("CONSENT_REVOKED",revokedDownload.errorCode());
            assertEquals("REVOKED",tx.execute(status->jdbc.queryForObject(
                "select status from report_export_requests where tenant_id=? and id=?",String.class,tenant,receipt.id())));
            assertEquals(Integer.valueOf(1),tx.execute(status->jdbc.queryForObject("""
                select count(*) from report_export_download_events where tenant_id=? and export_id=?
                  and outcome='REVOKED' and reason_code='CONSENT_REVOKED'
                """,Integer.class,tenant,receipt.id())));
            assertFalse(Files.exists(EXPORT_DIR.resolve(tenant.toString()).resolve(facility.toString()).resolve(receipt.id()+".csv")),
                "A withdrawn consent must invalidate and delete the private export");
            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->exports.requestSecondaryUse(
                facility,new AuditedReportExportService.ExportRequest("PATIENT_DIRECTORY",
                    "Research export after consent withdrawal","CSV",List.of("MRN","GIVEN_NAME"),Map.of())));
        } finally { TenantContext.clear();SecurityContextHolder.clearContext(); }
    }

    private static Path createExportDirectory(){
        try{return Files.createTempDirectory("medhub-private-export-it-");}
        catch(Exception e){throw new ExceptionInInitializerError(e);}
    }
}
