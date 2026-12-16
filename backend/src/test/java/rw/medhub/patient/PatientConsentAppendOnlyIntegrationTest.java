package rw.medhub.patient;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class PatientConsentAppendOnlyIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @AfterEach void clearTenant(){TenantContext.clear();}

    @Test
    void consentEventsCannotBeUpdatedOrDeleted(){
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID(),patient=UUID.randomUUID();
        UUID event=UUID.randomUUID();
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try{
            TenantContext.setTenantId(tenant);
            tx.executeWithoutResult(status->{
                jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                    tenant,"Consent test","Consent test");
                jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Consent test','CLINIC')",
                    facility,tenant,"CONSENT-"+tenant.toString().substring(0,8));
                jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://consent.test',?,'ACTIVE')",
                    actor,"actor-"+actor);
                jdbc.update("""
                  insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,
                    created_by,country_code,preferred_language)
                  values(?,?,? ,?,'Synthetic','Patient',?,'RW','en')
                  """,patient,tenant,facility,"UAT-"+patient,actor);
                jdbc.update("""
                  insert into patient_consent_events(
                    id,tenant_id,facility_id,patient_id,consent_type,purpose_code,status,scope,
                    policy_version,captured_by,capture_method
                  ) values(?,?,?,?,? ,?,'GRANTED','{}'::jsonb,'test-v1',?,'IN_PERSON')
                  """,event,tenant,facility,patient,"CARE","CARE_DELIVERY",actor);
            });
            assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->
                jdbc.update("update patient_consent_events set status='WITHDRAWN' where tenant_id=? and id=?",tenant,event)));
            assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->
                jdbc.update("delete from patient_consent_events where tenant_id=? and id=?",tenant,event)));
        }finally{
            TenantContext.setTenantId(tenant);
            tx.executeWithoutResult(status->{
                jdbc.update("delete from patient_consent_events where tenant_id=?",tenant);
                jdbc.update("delete from patient_records where tenant_id=?",tenant);
                jdbc.update("delete from facilities where tenant_id=?",tenant);
                jdbc.update("delete from organizations where id=?",tenant);
                jdbc.update("delete from app_users where id=?",actor);
            });
            TenantContext.clear();
        }
    }
}
