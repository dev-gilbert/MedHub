package rw.medhub.laboratory;

import java.util.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.concurrent.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@SpringBootTest
class LaboratoryWorkflowIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired LaboratoryService laboratory;
    @Autowired LaboratoryIntegrationService integrations;
    @Autowired LaboratoryCriticalEscalationService criticalEscalation;
    @MockitoBean MedHubAuthorization authorization;
    @MockitoBean AuditEventService audit;

    private record Fixture(UUID tenant,UUID facility,UUID prescriber,UUID verifier,UUID patient,UUID order,UUID service,UUID serviceVersion) {}

    @AfterEach void clear() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private void authenticate(UUID user) {
        Jwt jwt=Jwt.withTokenValue("synthetic-lab-token").header("alg","none")
            .issuer("https://medhub.test").subject(user.toString()).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    private Fixture fixture() { return fixture("TEXT"); }
    private Fixture fixture(String resultType) {
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),prescriber=UUID.randomUUID(),
            verifier=UUID.randomUUID(),patient=UUID.randomUUID(),encounter=UUID.randomUUID(),
            service=UUID.randomUUID(),version=UUID.randomUUID(),catalogVersion=UUID.randomUUID(),order=UUID.randomUUID();
        String unit="NUMERIC".equals(resultType)?"mmol/L":null;
        String referenceRange="NUMERIC".equals(resultType)?"3.5 - 5.5 mmol/L":"Synthetic reference";
        BigDecimal referenceLow="NUMERIC".equals(resultType)?new BigDecimal("3.5"):null;
        BigDecimal referenceHigh="NUMERIC".equals(resultType)?new BigDecimal("5.5"):null;
        BigDecimal criticalLow="NUMERIC".equals(resultType)?new BigDecimal("2.0"):null;
        BigDecimal criticalHigh="NUMERIC".equals(resultType)?new BigDecimal("7.0"):null;
        TenantContext.setTenantId(tenant);
        new TransactionTemplate(manager).executeWithoutResult(status->{
            db.update("insert into organizations(id,legal_name,display_name,status) values(?,'Synthetic lab organization','Synthetic lab organization','ACTIVE')",tenant);
            db.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,'LAB-IT','Synthetic laboratory clinic','CLINIC')",facility,tenant);
            db.update("insert into app_users(id,identity_issuer,identity_subject) values(?,'https://medhub.test',?)",prescriber,prescriber.toString());
            db.update("insert into app_users(id,identity_issuer,identity_subject) values(?,'https://medhub.test',?)",verifier,verifier.toString());
            db.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE'),(?,?,'ACTIVE')",tenant,prescriber,tenant,verifier);
            db.update("""
                insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,created_by)
                values(?,?,?,'SYNTHETIC-LAB','Synthetic','Patient',?)
                """,patient,tenant,facility,prescriber);
            db.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by) values(?,?,?,?)",tenant,facility,patient,prescriber);
            db.update("""
                insert into encounters(id,tenant_id,facility_id,patient_id,encounter_number,encounter_type,status,created_by)
                values(?,?,?,?,'SYNTHETIC-LAB-ENC','OUTPATIENT','IN_PROGRESS',?)
                """,encounter,tenant,facility,patient,prescriber);
            db.update("""
                insert into service_catalog(id,tenant_id,facility_id,service_code,display_name,category)
                values(?,?,?,'SYN-LAB-01','Synthetic laboratory test','LABORATORY')
                """,service,tenant,facility);
            db.update("""
                insert into service_catalog_versions(id,tenant_id,facility_id,service_id,version_number,service_code,
                  display_name,category,default_price,currency,billing_policy,requires_order,change_reason,created_by)
                values(?,?,?, ?,1,'SYN-LAB-01','Synthetic laboratory test','LABORATORY',0,'RWF','PREPAID',true,'Synthetic test fixture',?)
                """,version,tenant,facility,service,prescriber);
            db.update("""
                insert into lab_test_catalog_versions(id,tenant_id,facility_id,service_id,service_version_id,
                  version_number,test_code,display_name,specimen_type,result_type,unit,reference_range_text,
                  reference_low,reference_high,critical_low,critical_high,created_by)
                values(?,?,?,?,?,1,'SYN-LAB-01','Synthetic laboratory test','SERUM',?,?,?,?,?,?,?,?)
                """,catalogVersion,tenant,facility,service,version,resultType,unit,referenceRange,
                referenceLow,referenceHigh,criticalLow,criticalHigh,prescriber);
            db.update("""
                update lab_test_catalog_versions set status='APPROVED',approved_by=?,approved_at=now(),
                  approval_note='Synthetic clinical approval' where tenant_id=? and facility_id=? and id=?
                """,verifier,tenant,facility,catalogVersion);
            db.update("""
                insert into clinical_orders(id,tenant_id,facility_id,encounter_id,patient_id,service_id,
                  service_version_id,order_number,status,ordered_by)
                values(?,?,?,?,?,?,?,'SYN-LAB-ORDER','IN_PROGRESS',?)
                """,order,tenant,facility,encounter,patient,service,version,prescriber);
        });
        when(authorization.hasPermission(eq(facility),anyString())).thenReturn(true);
        return new Fixture(tenant,facility,prescriber,verifier,patient,order,service,version);
    }

    @Test void specimenResultAndAmendmentLifecyclePreservesVerifiedHistory() {
        Fixture f=fixture();
        authenticate(f.prescriber());
        UUID caseId=laboratory.register(f.facility(),f.order());
        laboratory.specimen(f.facility(),caseId,"COLLECT","SYNTHETIC-TUBE-001");
        laboratory.specimen(f.facility(),caseId,"RECEIVE",null);
        Integer custodyEvents=new TransactionTemplate(manager).execute(status->db.queryForObject("select count(*) from lab_specimen_events where tenant_id=? and case_id=?",Integer.class,f.tenant(),caseId));
        assertEquals(2,custodyEvents.intValue());
        Integer collectionActor=new TransactionTemplate(manager).execute(status->db.queryForObject("select count(*) from lab_specimen_events where tenant_id=? and case_id=? and event_type='COLLECTED' and actor_id=?",Integer.class,f.tenant(),caseId,f.prescriber()));
        Integer receiptActor=new TransactionTemplate(manager).execute(status->db.queryForObject("select count(*) from lab_specimen_events where tenant_id=? and case_id=? and event_type='RECEIVED' and actor_id=?",Integer.class,f.tenant(),caseId,f.prescriber()));
        assertEquals(1,collectionActor.intValue());
        assertEquals(1,receiptActor.intValue());
        laboratory.draft(f.facility(),caseId,"Synthetic result: within reference interval");

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
            ()->laboratory.verify(f.facility(),caseId));
        authenticate(f.verifier());
        UUID original=laboratory.verify(f.facility(),caseId);
        assertNotNull(original);

        authenticate(f.prescriber());
        laboratory.amendmentDraft(f.facility(),caseId,"Synthetic corrected result","Correction after instrument quality review");
        authenticate(f.verifier());
        UUID amendment=laboratory.verifyAmendment(f.facility(),caseId);
        assertNotNull(amendment);

        var results=laboratory.results(f.facility(),caseId);
        assertEquals(2,results.size());
        Map<String,Object> metrics=laboratory.turnaroundMetrics(f.facility(),LocalDate.now().minusDays(1),LocalDate.now());
        assertEquals(1,((Number)metrics.get("total_cases")).intValue());
        assertEquals(1,((Number)metrics.get("completed_cases")).intValue());
        assertNull(results.get(0).get("amends_id"));
        assertEquals(original,results.get(1).get("amends_id"));
        assertEquals("FINAL",new TransactionTemplate(manager).execute(status->db.queryForObject("select status from lab_cases where tenant_id=? and id=?",String.class,f.tenant(),caseId)));
        Integer draftCount=new TransactionTemplate(manager).execute(status->db.queryForObject("select count(*) from lab_drafts where tenant_id=? and case_id=?",Integer.class,f.tenant(),caseId));
        assertEquals(0,draftCount.intValue());
    }

    @Test void concurrentCollectionSerializesAndOnlyOneRequestWins() throws Exception {
        Fixture f=fixture();
        authenticate(f.prescriber());
        UUID caseId=laboratory.register(f.facility(),f.order());
        ExecutorService pool=Executors.newFixedThreadPool(2);
        CountDownLatch start=new CountDownLatch(1);
        try {
            Callable<Boolean> collect=()->{
                TenantContext.setTenantId(f.tenant());
                try {
                    authenticate(f.prescriber());
                    start.await();
                    laboratory.specimen(f.facility(),caseId,"COLLECT","SYNTHETIC-TUBE-RACE");
                    return true;
                } catch(IllegalArgumentException expected) {
                    return false;
                } finally {
                    TenantContext.clear();
                    SecurityContextHolder.clearContext();
                }
            };
            Future<Boolean> first=pool.submit(collect),second=pool.submit(collect);
            start.countDown();
            assertNotEquals(first.get(20,TimeUnit.SECONDS),second.get(20,TimeUnit.SECONDS));
            assertEquals("COLLECTED",new TransactionTemplate(manager).execute(status->db.queryForObject("select status from lab_cases where tenant_id=? and id=?",String.class,f.tenant(),caseId)));
            Integer collectedCount=new TransactionTemplate(manager).execute(status->db.queryForObject("select count(*) from lab_cases where tenant_id=? and id=? and status='COLLECTED'",Integer.class,f.tenant(),caseId));
            assertEquals(1,collectedCount.intValue());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void specimenIdentityAndVerifiedResultsCannotBeRewritten() {
        Fixture f=fixture();
        authenticate(f.prescriber());
        UUID caseId=laboratory.register(f.facility(),f.order());
        laboratory.specimen(f.facility(),caseId,"COLLECT","SYNTHETIC-TUBE-IMMUTABLE");
        laboratory.specimen(f.facility(),caseId,"RECEIVE",null);
        laboratory.draft(f.facility(),caseId,"Synthetic original");
        authenticate(f.verifier());
        UUID result=laboratory.verify(f.facility(),caseId);
        assertThrows(org.springframework.dao.DataAccessException.class,()->new TransactionTemplate(manager).execute(status->
            db.update("update lab_results set result_text='tampered' where tenant_id=? and id=?",f.tenant(),result)));
        assertThrows(org.springframework.dao.DataAccessException.class,()->new TransactionTemplate(manager).execute(status->
            db.update("update lab_cases set status='REQUESTED' where tenant_id=? and id=?",f.tenant(),caseId)));
    }
    @Test void rejectedSpecimenRequiresReasonAndRecordsRejectingActor() {
        Fixture f=fixture();
        authenticate(f.prescriber());
        UUID caseId=laboratory.register(f.facility(),f.order());
        laboratory.specimen(f.facility(),caseId,"COLLECT","SYNTHETIC-TUBE-REJECT");
        laboratory.specimen(f.facility(),caseId,"REJECT","Synthetic hemolysis rejection");
        assertEquals("REJECTED",new TransactionTemplate(manager).execute(status->db.queryForObject(
            "select status from lab_cases where tenant_id=? and id=?",String.class,f.tenant(),caseId)));
        Integer rejectionEvent=new TransactionTemplate(manager).execute(status->db.queryForObject(
            "select count(*) from lab_specimen_events where tenant_id=? and case_id=? and event_type='REJECTED' and actor_id=? and reason=?",
            Integer.class,f.tenant(),caseId,f.prescriber(),"Synthetic hemolysis rejection"));
        assertEquals(1,rejectionEvent.intValue());
        laboratory.specimen(f.facility(),caseId,"COLLECT","SYNTHETIC-TUBE-RECOLLECTED");
        laboratory.specimen(f.facility(),caseId,"RECEIVE",null);
        Integer custodyCount=new TransactionTemplate(manager).execute(status->db.queryForObject("select count(*) from lab_specimen_events where tenant_id=? and case_id=?",Integer.class,f.tenant(),caseId));
        assertEquals(4,custodyCount.intValue());
        Integer recollectionCount=new TransactionTemplate(manager).execute(status->db.queryForObject("select count(*) from lab_specimen_events where tenant_id=? and case_id=? and event_type='RECOLLECTED'",Integer.class,f.tenant(),caseId));
        assertEquals(1,recollectionCount.intValue());
        assertEquals("RECEIVED",new TransactionTemplate(manager).execute(status->db.queryForObject("select status from lab_cases where tenant_id=? and id=?",String.class,f.tenant(),caseId)));
    }

    @Test void criticalResultRequiresAcknowledgementByOrderingClinician() {
        Fixture f=fixture();
        authenticate(f.prescriber());
        UUID caseId=laboratory.register(f.facility(),f.order());
        laboratory.specimen(f.facility(),caseId,"COLLECT","SYNTHETIC-CRITICAL-TUBE");
        laboratory.specimen(f.facility(),caseId,"RECEIVE",null);
        laboratory.draft(f.facility(),caseId,"Synthetic critical result",true,
            "Synthetic critical threshold review");
        authenticate(f.verifier());
        UUID result=laboratory.verify(f.facility(),caseId);
        assertNotNull(result);

        authenticate(f.prescriber());
        var notifications=laboratory.criticalNotifications(f.facility());
        assertEquals(1,notifications.size());
        UUID notificationId=(UUID)notifications.get(0).get("id");
        assertEquals("PENDING",notifications.get(0).get("status"));
        assertEquals("Synthetic critical threshold review",notifications.get(0).get("critical_reason"));
        authenticate(f.verifier());
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
            ()->laboratory.acknowledgeCritical(f.facility(),notificationId,"Wrong clinician acknowledgement"));

        authenticate(f.prescriber());
        laboratory.acknowledgeCritical(f.facility(),notificationId,
            "Reviewed result and documented follow-up action");
        var acknowledged=laboratory.criticalNotifications(f.facility());
        assertEquals("ACKNOWLEDGED",acknowledged.get(0).get("status"));
        assertEquals(f.prescriber(),acknowledged.get(0).get("acknowledged_by"));
        assertThrows(IllegalArgumentException.class,
            ()->laboratory.acknowledgeCritical(f.facility(),notificationId,"Duplicate acknowledgement"));
        assertThrows(org.springframework.dao.DataAccessException.class,()->new TransactionTemplate(manager).execute(status->
            db.update("update lab_critical_notifications set acknowledgement_note='tampered' where tenant_id=? and id=?",
                f.tenant(),notificationId)));
        assertThrows(org.springframework.dao.DataAccessException.class,()->new TransactionTemplate(manager).execute(status->
            db.update("delete from lab_critical_notifications where tenant_id=? and id=?",f.tenant(),notificationId)));
    }


    @Test
    void numericCataloguePinsVersionAndAutomaticallyFlagsCriticalResults() {
        Fixture x=fixture("NUMERIC");
        authenticate(x.prescriber());
        UUID caseId=laboratory.register(x.facility(),x.order());
        UUID pinned=new TransactionTemplate(manager).execute(tx->db.queryForObject(
            "select catalog_version_id from lab_cases where tenant_id=? and id=?",UUID.class,x.tenant(),caseId));
        assertNotNull(pinned);
        laboratory.specimen(x.facility(),caseId,"COLLECT","SYNTHETIC-NUMERIC-SPECIMEN");
        laboratory.specimen(x.facility(),caseId,"RECEIVE",null);
        assertThrows(IllegalArgumentException.class,()->laboratory.draft(x.facility(),caseId,null,
            new BigDecimal("1.5"),"mg/dL",false,null));
        laboratory.draft(x.facility(),caseId,null,new BigDecimal("1.5"),"mmol/L",false,null);
        authenticate(x.verifier());
        UUID result=laboratory.verify(x.facility(),caseId);
        Map<String,Object> row=new TransactionTemplate(manager).execute(tx->db.queryForMap(
            "select result_numeric,result_unit,reference_range_snapshot,result_flag,critical_flag,critical_reason from lab_results where tenant_id=? and id=?",
            x.tenant(),result));
        assertEquals(new BigDecimal("1.5000"),row.get("result_numeric"));
        assertEquals("mmol/L",row.get("result_unit"));
        assertEquals("3.5 - 5.5 mmol/L",row.get("reference_range_snapshot"));
        assertEquals("CRITICAL_LOW",row.get("result_flag"));
        assertEquals(Boolean.TRUE,row.get("critical_flag"));
        assertTrue(String.valueOf(row.get("critical_reason")).contains("critical lower limit"));
    }


    @Test
    void catalogueDraftRequiresIndependentApprovalAndRetirement() {
        Fixture x=fixture();
        UUID oldVersion=new TransactionTemplate(manager).execute(tx->db.queryForObject(
            "select id from lab_test_catalog_versions where tenant_id=? and facility_id=? and service_id=? and status='APPROVED'",
            UUID.class,x.tenant(),x.facility(),x.service()));
        authenticate(x.verifier());
        laboratory.retireCatalogVersion(x.facility(),oldVersion,"Synthetic version superseded for governance test");
        authenticate(x.prescriber());
        UUID draft=laboratory.createCatalogVersion(x.facility(),new LaboratoryService.CatalogVersionInput(
            x.service(),x.serviceVersion(),"SYN-LAB-02","Synthetic laboratory test v2","SERUM","TEXT",null,
            "Synthetic revised range",null,null,null,null,LocalDate.now(),null));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
            ()->laboratory.approveCatalogVersion(x.facility(),draft,"Creator cannot approve own catalogue version"));
        authenticate(x.verifier());
        laboratory.approveCatalogVersion(x.facility(),draft,"Independent synthetic clinical approval");
        assertEquals("APPROVED",new TransactionTemplate(manager).execute(tx->db.queryForObject(
            "select status from lab_test_catalog_versions where tenant_id=? and id=?",String.class,x.tenant(),draft)));
        assertEquals("RETIRED",new TransactionTemplate(manager).execute(tx->db.queryForObject(
            "select status from lab_test_catalog_versions where tenant_id=? and id=?",String.class,x.tenant(),oldVersion)));
    }


    @Test
    void concurrentVerificationFinalizesOneImmutableLaboratoryResult() throws Exception {
        Fixture x=fixture();
        authenticate(x.prescriber());
        UUID caseId=laboratory.register(x.facility(),x.order());
        laboratory.specimen(x.facility(),caseId,"COLLECT","SYNTHETIC-CONCURRENT-SPECIMEN");
        laboratory.specimen(x.facility(),caseId,"RECEIVE",null);
        laboratory.draft(x.facility(),caseId,"Concurrent synthetic result",false,null);
        CountDownLatch start=new CountDownLatch(1);
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> verify=()->{
                TenantContext.setTenantId(x.tenant());
                authenticate(x.verifier());
                try {
                    start.await();
                    laboratory.verify(x.facility(),caseId);
                    return true;
                } catch(IllegalArgumentException conflict) {
                    return false;
                } finally {
                    TenantContext.clear();
                    SecurityContextHolder.clearContext();
                }
            };
            Future<Boolean> first=pool.submit(verify),second=pool.submit(verify);
            start.countDown();
            int successes=(first.get(15,TimeUnit.SECONDS)?1:0)+(second.get(15,TimeUnit.SECONDS)?1:0);
            assertEquals(1,successes);
            TenantContext.setTenantId(x.tenant());
            assertEquals(Integer.valueOf(1),new TransactionTemplate(manager).execute(tx->db.queryForObject(
                "select count(*) from lab_results where tenant_id=? and facility_id=? and case_id=?",
                Integer.class,x.tenant(),x.facility(),caseId)));
            TenantContext.setTenantId(x.tenant());
            assertEquals("FINAL",new TransactionTemplate(manager).execute(tx->db.queryForObject(
                "select status from lab_cases where tenant_id=? and facility_id=? and id=?",
                String.class,x.tenant(),x.facility(),caseId)));
        } finally { pool.shutdownNow(); }
    }

    @Test
    void approvedDemographicIntervalIsPinnedOnVerifiedResult() {
        Fixture x=fixture("NUMERIC");
        UUID oldVersion=new TransactionTemplate(manager).execute(tx->db.queryForObject(
            "select id from lab_test_catalog_versions where tenant_id=? and facility_id=? and service_id=? and status='APPROVED'",
            UUID.class,x.tenant(),x.facility(),x.service()));
        authenticate(x.verifier());
        laboratory.retireCatalogVersion(x.facility(),oldVersion,"Synthetic interval test");
        authenticate(x.prescriber());
        UUID version=laboratory.createCatalogVersion(x.facility(),new LaboratoryService.CatalogVersionInput(
            x.service(),x.serviceVersion(),"SYN-LAB-02","Synthetic numeric","SERUM","NUMERIC","mmol/L",
            "Fallback",new BigDecimal("3.5"),new BigDecimal("5.5"),new BigDecimal("2"),new BigDecimal("7"),
            LocalDate.now(),null));
        UUID interval=laboratory.addReferenceInterval(x.facility(),version,new LaboratoryService.ReferenceIntervalInput(
            "ANY",0,null,"mmol/L","Synthetic interval",new BigDecimal("4"),new BigDecimal("6"),
            new BigDecimal("3"),null));
        assertThrows(org.springframework.dao.DataAccessException.class,()->laboratory.addReferenceInterval(
            x.facility(),version,new LaboratoryService.ReferenceIntervalInput("ANY",0,null,"mmol/L",
            "Overlapping",null,null,null,null)));
        authenticate(x.verifier());
        laboratory.approveCatalogVersion(x.facility(),version,"Synthetic independent approval");
        authenticate(x.prescriber());
        UUID caseId=laboratory.register(x.facility(),x.order());
        laboratory.specimen(x.facility(),caseId,"COLLECT","SYN-INTERVAL");
        laboratory.specimen(x.facility(),caseId,"RECEIVE",null);
        Map<String,Object> worklistRow=laboratory.worklist(x.facility()).stream()
            .filter(row->caseId.equals(row.get("id"))).findFirst().orElseThrow();
        assertEquals(interval,worklistRow.get("reference_interval_id"));
        assertNull(worklistRow.get("critical_high"),"A selected interval must not inherit a missing bound from the default");
        laboratory.draft(x.facility(),caseId,null,new BigDecimal("2.5"),"mmol/L",false,null);
        authenticate(x.verifier());
        UUID result=laboratory.verify(x.facility(),caseId);
        Map<String,Object> row=new TransactionTemplate(manager).execute(tx->db.queryForMap(
            "select reference_interval_id,result_flag,reference_low_snapshot,critical_low_snapshot,critical_high_snapshot from lab_results where tenant_id=? and id=?",
            x.tenant(),result));
        assertEquals(interval,row.get("reference_interval_id"));
        assertNull(row.get("critical_high_snapshot"));
        assertEquals("CRITICAL_LOW",row.get("result_flag"));
        assertEquals(0,new BigDecimal("4").compareTo((BigDecimal)row.get("reference_low_snapshot")));
        assertEquals(0,new BigDecimal("3").compareTo((BigDecimal)row.get("critical_low_snapshot")));
    }

    @Test void criticalResultEscalatesToAuthorizedBackupAndBackupAcknowledgementStopsFurtherEscalation() {
        Fixture f=fixture("NUMERIC");
        TenantContext.setTenantId(f.tenant());
        UUID verifierMembership=new TransactionTemplate(manager).execute(status->db.queryForObject("""
            select id from tenant_memberships where tenant_id=? and user_id=?
            """,UUID.class,f.tenant(),f.verifier()));
        new TransactionTemplate(manager).executeWithoutResult(status->{
            db.update("insert into facility_memberships(tenant_id,facility_id,membership_id) values(?,?,?)",
                f.tenant(),f.facility(),verifierMembership);
            UUID role=db.queryForObject("""
                insert into tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
                values(?,'SYNTHETIC_CRITICAL_ACK','Synthetic critical acknowledger','Synthetic test role','FACILITY',false,true)
                returning id
                """,UUID.class,f.tenant());
            db.update("insert into tenant_role_permissions(tenant_id,role_id,permission_key) values(?,?,'lab.critical.acknowledge')",
                f.tenant(),role);
            db.update("""
                insert into membership_role_assignments(tenant_id,membership_id,role_id,facility_id)
                values(?,?,?,?)
                """,f.tenant(),verifierMembership,role,f.facility());
        });

        authenticate(f.prescriber());
        UUID caseId=laboratory.register(f.facility(),f.order());
        laboratory.specimen(f.facility(),caseId,"COLLECT","SYNTHETIC-ESCALATION-TUBE");
        laboratory.specimen(f.facility(),caseId,"RECEIVE",null);
        UUID resultId=UUID.randomUUID();
        new TransactionTemplate(manager).executeWithoutResult(status->{
            db.update("""
                insert into lab_results(id,tenant_id,facility_id,case_id,result_text,result_numeric,result_unit,
                  result_flag,entered_by,verified_by,critical_flag,critical_reason)
                values(?,?,?,?, '8.0',8.0,'mmol/L','CRITICAL_HIGH',?,?,true,'Synthetic critical threshold breach')
                """,resultId,f.tenant(),f.facility(),caseId,f.prescriber(),f.verifier());
            db.update("update lab_cases set status='FINAL' where tenant_id=? and facility_id=? and id=?",
                f.tenant(),f.facility(),caseId);
            db.update("""
                insert into lab_critical_notifications(tenant_id,facility_id,case_id,result_id,recipient_user_id,created_at)
                values(?,?,?,?,?,now()-interval '2 minutes')
                """,f.tenant(),f.facility(),caseId,resultId,f.prescriber());
        });

        authenticate(f.prescriber());
        UUID policy=criticalEscalation.createPolicy(f.facility(),1,1,1);
        criticalEscalation.addRecipient(f.facility(),policy,1,f.verifier());
        authenticate(f.verifier());
        criticalEscalation.approvePolicy(f.facility(),policy,"Synthetic facility escalation policy approval");

        int escalated=criticalEscalation.escalateDueForTenant(f.tenant(),10);
        assertEquals(1,escalated);
        UUID eventId=new TransactionTemplate(manager).execute(status->db.queryForObject("""
            select id from lab_critical_escalation_events
            where tenant_id=? and facility_id=? and notification_id=(
              select id from lab_critical_notifications where tenant_id=? and result_id=?
            ) and recipient_user_id=?
            """,UUID.class,f.tenant(),f.facility(),f.tenant(),resultId,f.verifier()));
        assertNotNull(eventId);
        assertEquals("IN_APP_DELIVERED",new TransactionTemplate(manager).execute(status->db.queryForObject(
            "select delivery_status from lab_critical_escalation_events where tenant_id=? and id=?",
            String.class,f.tenant(),eventId)));

        authenticate(f.verifier());
        criticalEscalation.acknowledge(f.facility(),eventId,"Synthetic backup clinician action recorded");
        assertEquals("ACKNOWLEDGED",new TransactionTemplate(manager).execute(status->db.queryForObject(
            "select status from lab_critical_escalation_events where tenant_id=? and id=?",
            String.class,f.tenant(),eventId)));

        authenticate(f.prescriber());
        var notifications=laboratory.criticalNotifications(f.facility());
        assertEquals("ACKNOWLEDGED",notifications.getFirst().get("status"));
        assertEquals(f.verifier(),notifications.getFirst().get("acknowledged_by"));
    }

    @Test void approvedPanelAndUnitConversionAreVersionBoundAndAppliedBeforeThresholdEvaluation() {
        Fixture f=fixture("NUMERIC");
        UUID catalogVersion=new TransactionTemplate(manager).execute(status->db.queryForObject("""
            select id from lab_test_catalog_versions where tenant_id=? and facility_id=? and service_id=?
            """,UUID.class,f.tenant(),f.facility(),f.service()));
        authenticate(f.prescriber());
        UUID panel=laboratory.createPanel(f.facility(),"SYN-PANEL","Synthetic panel");
        laboratory.addPanelItem(f.facility(),panel,catalogVersion,1,true);
        UUID conversion=laboratory.createUnitConversion(f.facility(),catalogVersion,
            new LaboratoryService.UnitConversionInput("mg/dL","mmol/L",new BigDecimal("0.0555"),BigDecimal.ZERO));
        authenticate(f.verifier());
        laboratory.approvePanel(f.facility(),panel,"Synthetic panel clinical approval");
        laboratory.approveUnitConversion(f.facility(),conversion,"Synthetic unit conversion clinical approval");

        authenticate(f.prescriber());
        UUID caseId=laboratory.register(f.facility(),f.order());
        laboratory.specimen(f.facility(),caseId,"COLLECT","SYNTHETIC-CONVERSION-TUBE");
        laboratory.specimen(f.facility(),caseId,"RECEIVE",null);
        laboratory.draft(f.facility(),caseId,"",new BigDecimal("90"),"mg/dL",false,null);

        Map<String,Object> draft=new TransactionTemplate(manager).execute(status->db.queryForMap("""
            select result_numeric,result_unit,result_flag from lab_drafts
            where tenant_id=? and facility_id=? and case_id=?
            """,f.tenant(),f.facility(),caseId));
        assertEquals(0,new BigDecimal("4.9950").compareTo((BigDecimal)draft.get("result_numeric")));
        assertEquals("mmol/L",draft.get("result_unit"));
        assertEquals("NORMAL",draft.get("result_flag"));
        assertEquals("APPROVED",new TransactionTemplate(manager).execute(status->db.queryForObject(
            "select status from lab_test_panels where tenant_id=? and id=?",String.class,f.tenant(),panel)));
    }

    @Test void analyzerMessagesAreIdempotentQuarantinedAndRequireIndependentReview() {
        Fixture f=fixture("NUMERIC");
        UUID catalogVersion=new TransactionTemplate(manager).execute(status->db.queryForObject("""
            select id from lab_test_catalog_versions where tenant_id=? and facility_id=? and service_id=?
            """,UUID.class,f.tenant(),f.facility(),f.service()));
        authenticate(f.prescriber());
        UUID adapter=integrations.registerAdapter(f.facility(),"SYN-ANALYZER","Synthetic analyzer");
        integrations.mapCode(f.facility(),adapter,"GLU",catalogVersion);
        UUID caseId=laboratory.register(f.facility(),f.order());
        laboratory.specimen(f.facility(),caseId,"COLLECT","SYNTHETIC-ANALYZER-TUBE");
        laboratory.specimen(f.facility(),caseId,"RECEIVE",null);
        var message=new LaboratoryIntegrationService.AnalyzerMessage(adapter,"SYN-MSG-001",
            "SYNTHETIC-ANALYZER-TUBE","GLU","4.8","mmol/L",java.time.OffsetDateTime.now());
        UUID first=integrations.ingest(f.facility(),message);
        UUID duplicate=integrations.ingest(f.facility(),message);
        assertEquals(first,duplicate);
        assertEquals("READY_FOR_REVIEW",new TransactionTemplate(manager).execute(status->db.queryForObject(
            "select status from lab_analyzer_messages where tenant_id=? and id=?",String.class,f.tenant(),first)));
        Integer draftsBeforeReview=new TransactionTemplate(manager).execute(status->db.queryForObject(
            "select count(*) from lab_drafts where tenant_id=? and facility_id=? and case_id=?",
            Integer.class,f.tenant(),f.facility(),caseId));
        assertEquals(0,draftsBeforeReview.intValue());

        authenticate(f.verifier());
        integrations.decide(f.facility(),first,true,"Synthetic analyzer result accepted for clinical review");
        assertEquals("ACCEPTED",new TransactionTemplate(manager).execute(status->db.queryForObject(
            "select status from lab_analyzer_messages where tenant_id=? and id=?",String.class,f.tenant(),first)));
        Integer draftsAfterReview=new TransactionTemplate(manager).execute(status->db.queryForObject(
            "select count(*) from lab_drafts where tenant_id=? and facility_id=? and case_id=?",
            Integer.class,f.tenant(),f.facility(),caseId));
        assertEquals(0,draftsAfterReview.intValue());
    }

}
