package rw.medhub.patient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.UUID;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class PatientDuplicateMergeServiceIntegrationTest {
    @Autowired PatientDuplicateMergeService merges;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean MedHubAuthorization authorization;

    @AfterEach void clear(){
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test void independentlyApprovedMergeMovesOperationalIdentityAndRetainsSourceProvenance(){
        when(authorization.hasPermission(any(),anyString())).thenReturn(true);
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID();
        UUID reviewer=UUID.randomUUID(),proposer=UUID.randomUUID(),approver=UUID.randomUUID();
        UUID survivor=UUID.randomUUID(),source=UUID.randomUUID(),reviewId=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try{
            tx.executeWithoutResult(status->{
                jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                    tenant,"Merge service integration","Merge service integration");
                jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Merge service integration','CLINIC')",
                    facility,tenant,"MSI-"+tenant.toString().substring(0,8));
                insertActor(tenant,reviewer,"reviewer");
                insertActor(tenant,proposer,"proposer");
                insertActor(tenant,approver,"approver");
                insertPatient(tenant,facility,reviewer,survivor,"SURVIVOR-"+survivor);
                insertPatient(tenant,facility,reviewer,source,"SOURCE-"+source);
                jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason) values(?,?,?,?,'REGISTRATION')",
                    tenant,facility,survivor,reviewer);
                jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason) values(?,?,?,?,'REGISTRATION')",
                    tenant,facility,source,reviewer);
                jdbc.update("""
                  insert into patient_identifiers(tenant_id,facility_id,patient_id,identifier_type,assigning_authority,
                    identifier_value,normalized_value) values(?,?,?,'NATIONAL_ID','TEST',?,?)
                  """,tenant,facility,source,"synthetic-id-"+source,"SYNTHETIC-"+source);
                jdbc.update("""
                  insert into patient_relationships(tenant_id,facility_id,patient_id,relationship_type,contact_name)
                  values(?,?,?,'GUARDIAN','Synthetic guardian')
                  """,tenant,facility,source);
                UUID invoiceId=UUID.randomUUID();
                jdbc.update("""
                  insert into invoices(id,tenant_id,facility_id,patient_id,invoice_number,status,billing_policy,
                    currency,subtotal,tax_total,total,amount_paid,created_by)
                  values(?,?,?,?,?,'DRAFT','POSTPAID','RWF',1000,0,1000,0,?)
                  """,invoiceId,tenant,facility,source,"INV-"+source,reviewer);
                jdbc.update("""
                  insert into invoice_lines(tenant_id,invoice_id,description,quantity,unit_price,line_total)
                  values(?,?,'Synthetic consultation',1,1000,1000)
                  """,tenant,invoiceId);
                jdbc.update("""
                  update invoices set status='ISSUED',issued_at=now()
                   where tenant_id=? and id=?
                  """,tenant,invoiceId);
                jdbc.update("""
                  insert into patient_duplicate_reviews(id,tenant_id,facility_id,candidate_patient_id,
                    possible_match_patient_id,review_reason)
                  values(?,?,?,?,?,'Synthetic duplicate review')
                  """,reviewId,tenant,facility,source,survivor);
            });

            authenticate(reviewer);
            merges.decideReview(facility,reviewId,"CONFIRMED_DUPLICATE","Synthetic identity evidence reviewed independently");
            authenticate(proposer);
            UUID request=merges.proposeMerge(facility,reviewId,survivor,source,
                "Synthetic patient duplicate confirmed after identifier and demographic review");
            authenticate(approver);
            merges.approveMerge(facility,request,"Independent approval after source and survivor record comparison");
            authenticate(reviewer);
            var result=merges.executeMerge(facility,request);

            assertEquals(survivor,result.survivingPatientId());
            assertEquals(source,result.mergedPatientId());
            assertEquals(1,result.identifiersMoved());
            tx.executeWithoutResult(status->{
                assertEquals("MERGED",jdbc.queryForObject(
                    "select record_status from patient_records where tenant_id=? and id=?",String.class,tenant,source));
                assertEquals("REVOKED",jdbc.queryForObject(
                    "select access_status from patient_facility_access where tenant_id=? and facility_id=? and patient_id=?",
                    String.class,tenant,facility,source));
                assertEquals(survivor,jdbc.queryForObject(
                    "select merged_into_patient_id from patient_records where tenant_id=? and id=?",UUID.class,tenant,source));
                assertEquals(1,jdbc.queryForObject(
                    "select count(*) from patient_identifiers where tenant_id=? and patient_id=?",Integer.class,tenant,survivor));
                assertEquals(source,jdbc.queryForObject(
                    "select patient_id from invoices where tenant_id=? and invoice_number=?",UUID.class,tenant,"INV-"+source));
                assertEquals(1,result.invoicesRetainedForFinancialProvenance());
                assertEquals(1,jdbc.queryForObject(
                    "select count(*) from patient_merge_history where tenant_id=? and id=? and merged_patient_id=?",
                    Integer.class,tenant,result.historyId(),source));
                assertEquals(source,jdbc.queryForObject(
                    "select patient_id from patient_relationships where tenant_id=? and contact_name='Synthetic guardian'",
                    UUID.class,tenant));
                assertEquals("EXECUTED",jdbc.queryForObject(
                    "select status from patient_merge_requests where tenant_id=? and id=?",String.class,tenant,request));
            });
        }finally{TenantContext.clear();SecurityContextHolder.clearContext();}
    }

    private void insertActor(UUID tenant,UUID id,String subject){
        jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://merge-service.test',?,'ACTIVE')",
            id,subject+"-"+id);
        jdbc.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE')",tenant,id);
    }
    private void insertPatient(UUID tenant,UUID facility,UUID actor,UUID id,String mrn){
        jdbc.update("""
          insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,
            created_by,country_code,preferred_language)
          values(?,?,?,?,'Synthetic','Patient',?,'RW','en')
          """,id,tenant,facility,mrn,actor);
    }
    private void authenticate(UUID actor){
        String subject=jdbc.queryForObject("select identity_subject from app_users where id=?",String.class,actor);
        Jwt jwt=Jwt.withTokenValue("synthetic-"+actor).header("alg","none")
            .issuer("https://merge-service.test").subject(subject)
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }
}
