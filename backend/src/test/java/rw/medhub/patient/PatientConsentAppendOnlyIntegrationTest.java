package rw.medhub.patient;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;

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

    @Test void consentEventsCannotBeUpdated(){assertMutationRejected(false);}
    @Test void consentEventsCannotBeDeleted(){assertMutationRejected(true);}


    @Test void refusalAndWithdrawalAreDistinctHistoricalEvents(){
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID(),patient=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try{
            tx.executeWithoutResult(status->{
                jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                    tenant,"Consent history test","Consent history test");
                jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Consent history test','CLINIC')",
                    facility,tenant,"CH-"+tenant.toString().substring(0,8));
                jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://consent.test',?,'ACTIVE')",
                    actor,"history-"+actor);
                jdbc.update("""
                  insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,
                    created_by,country_code,preferred_language)
                  values(?,?,?,?,'Synthetic','Patient',?,'RW','en')
                  """,patient,tenant,facility,"HIST-"+patient,actor);
                jdbc.update("""
                  insert into patient_consent_events(tenant_id,facility_id,patient_id,consent_type,purpose_code,
                    status,scope,policy_version,captured_by,capture_method,effective_at)
                  values(?,?,?,'COMMUNICATION','SMS_REMINDERS','REFUSED','{}'::jsonb,'policy-1',?,'IN_PERSON',now())
                  """,tenant,facility,patient,actor);
                jdbc.update("""
                  insert into patient_consent_events(tenant_id,facility_id,patient_id,consent_type,purpose_code,
                    status,scope,policy_version,captured_by,capture_method,effective_at)
                  values(?,?,?,'COMMUNICATION','SMS_REMINDERS','WITHDRAWN','{}'::jsonb,'policy-1',?,'IN_PERSON',now()+interval '1 second')
                  """,tenant,facility,patient,actor);
                assertEquals(2,jdbc.queryForObject("""
                  select count(*) from patient_consent_events where tenant_id=? and patient_id=?
                    and consent_type='COMMUNICATION' and purpose_code='SMS_REMINDERS'
                  """,Integer.class,tenant,patient));
                assertEquals(1,jdbc.queryForObject("""
                  select count(*) from patient_consent_events where tenant_id=? and patient_id=? and status='REFUSED'
                  """,Integer.class,tenant,patient));
                assertEquals(1,jdbc.queryForObject("""
                  select count(*) from patient_consent_events where tenant_id=? and patient_id=? and status='WITHDRAWN'
                  """,Integer.class,tenant,patient));
            });
        }finally{TenantContext.clear();}
    }

    private void assertMutationRejected(boolean delete){
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID(),patient=UUID.randomUUID(),event=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try{
            assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->{
                jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                    tenant,"Consent test","Consent test");
                jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Consent test','CLINIC')",
                    facility,tenant,"CONSENT-"+tenant.toString().substring(0,8));
                jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://consent.test',?,'ACTIVE')",
                    actor,"actor-"+actor);
                jdbc.update("""
                  insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,
                    created_by,country_code,preferred_language)
                  values(?,?,?,?,'Synthetic','Patient',?,'RW','en')
                  """,patient,tenant,facility,"UAT-"+patient,actor);
                jdbc.update("""
                  insert into patient_consent_events(
                    id,tenant_id,facility_id,patient_id,consent_type,purpose_code,status,scope,
                    policy_version,captured_by,capture_method
                  ) values(?,?,?,?,?,?,'GRANTED','{}'::jsonb,'test-v1',?,'IN_PERSON')
                  """,event,tenant,facility,patient,"CARE","CARE_DELIVERY",actor);
                if(delete) jdbc.update("delete from patient_consent_events where tenant_id=? and id=?",tenant,event);
                else jdbc.update("update patient_consent_events set status='WITHDRAWN' where tenant_id=? and id=?",tenant,event);
            }));
        }finally{TenantContext.clear();}
    }
}
