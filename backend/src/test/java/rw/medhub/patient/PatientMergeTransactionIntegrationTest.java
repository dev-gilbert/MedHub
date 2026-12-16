package rw.medhub.patient;

import static org.junit.jupiter.api.Assertions.*;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** PostgreSQL integration test: a late FK failure must roll back earlier merge writes. */
@SpringBootTest
class PatientMergeTransactionIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @AfterEach void clearTenant(){TenantContext.clear();}

    @Test void failedMergeRollsBackIdentifierTransferAndSourceStatus(){
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID();
        UUID survivor=UUID.randomUUID(),source=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try{
            tx.executeWithoutResult(status->{
                jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                    tenant,"Merge test","Merge test");
                jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Merge test','CLINIC')",
                    facility,tenant,"MRG-"+tenant.toString().substring(0,8));
                jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://merge.test',?,'ACTIVE')",
                    actor,"actor-"+actor);
                insertPatient(tenant,facility,actor,survivor,"SURVIVOR-"+survivor);
                insertPatient(tenant,facility,actor,source,"SOURCE-"+source);
                jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason) values(?,?,?,?,'REGISTRATION')",
                    tenant,facility,survivor,actor);
                jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason) values(?,?,?,?,'REGISTRATION')",
                    tenant,facility,source,actor);
                jdbc.update("""
                  insert into patient_identifiers(tenant_id,facility_id,patient_id,identifier_type,assigning_authority,
                    identifier_value,normalized_value) values(?,?,?,'NATIONAL_ID','TEST',?,?)
                  """,tenant,facility,source,"source-id-"+source,"SOURCE-"+source);
            });
            assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->{
                jdbc.update("update patient_identifiers set patient_id=? where tenant_id=? and patient_id=?",
                    survivor,tenant,source);
                // Deliberately violate the self-FK after an earlier successful write.
                jdbc.update("update patient_records set record_status='MERGED',merged_into_patient_id=? where tenant_id=? and id=?",
                    UUID.randomUUID(),tenant,source);
            }));
            Integer[] identifierOwner={0};
            String[] sourceStatus={null};
            tx.executeWithoutResult(status->{
                identifierOwner[0]=jdbc.queryForObject(
                    "select count(*) from patient_identifiers where tenant_id=? and patient_id=?",Integer.class,tenant,source);
                sourceStatus[0]=jdbc.queryForObject(
                    "select record_status from patient_records where tenant_id=? and id=?",String.class,tenant,source);
            });
            assertEquals(1,identifierOwner[0]);
            assertEquals("ACTIVE",sourceStatus[0]);
        }finally{TenantContext.clear();}
    }

    @Test void mergedIdentityRejectsNewIdentifiers(){
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID();
        UUID survivor=UUID.randomUUID(),source=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try{
            tx.executeWithoutResult(status->{
                jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                    tenant,"Merged guard test","Merged guard test");
                jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Merged guard test','CLINIC')",
                    facility,tenant,"MGD-"+tenant.toString().substring(0,8));
                jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://merged-guard.test',?,'ACTIVE')",
                    actor,"actor-"+actor);
                insertPatient(tenant,facility,actor,survivor,"SURVIVOR-"+survivor);
                insertPatient(tenant,facility,actor,source,"SOURCE-"+source);
                jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason) values(?,?,?,?,'REGISTRATION')",
                    tenant,facility,source,actor);
                jdbc.update("update patient_records set record_status='MERGED',merged_into_patient_id=? where tenant_id=? and id=?",
                    survivor,tenant,source);
            });
            tx.executeWithoutResult(status->jdbc.update("""
              update patient_facility_access set access_status='REVOKED',revoked_by=?,revoked_at=now()
               where tenant_id=? and facility_id=? and patient_id=?
              """,actor,tenant,facility,source));
            assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->jdbc.update("""
              update patient_facility_access set access_status='ACTIVE',revoked_by=null,revoked_at=null
               where tenant_id=? and facility_id=? and patient_id=?
              """,tenant,facility,source)));
            assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->
                jdbc.update("""
                  insert into patient_identifiers(tenant_id,facility_id,patient_id,identifier_type,assigning_authority,
                    identifier_value,normalized_value) values(?,?,?,'NATIONAL_ID','TEST',?,?)
                  """,tenant,facility,source,"new-id-"+source,"NEW-"+source)));
        }finally{TenantContext.clear();}
    }

    @Test void concurrentPatientWriteWaitsForMergeAndIsRejectedAfterSourceBecomesMerged() throws Exception {
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID();
        UUID survivor=UUID.randomUUID(),source=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate setup=new TransactionTemplate(transactionManager);
        try{
            setup.executeWithoutResult(status->{
                jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                    tenant,"Concurrent merge test","Concurrent merge test");
                jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Concurrent merge test','CLINIC')",
                    facility,tenant,"CMG-"+tenant.toString().substring(0,8));
                jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://concurrent-merge.test',?,'ACTIVE')",
                    actor,"actor-"+actor);
                insertPatient(tenant,facility,actor,survivor,"SURVIVOR-"+survivor);
                insertPatient(tenant,facility,actor,source,"SOURCE-"+source);
                jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason) values(?,?,?,?,'REGISTRATION')",
                    tenant,facility,survivor,actor);
                jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason) values(?,?,?,?,'REGISTRATION')",
                    tenant,facility,source,actor);
            });
        }finally{TenantContext.clear();}

        CountDownLatch sourceLocked=new CountDownLatch(1);
        CountDownLatch writeAttempting=new CountDownLatch(1);
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            Future<?> merge=pool.submit(()->{
                TenantContext.setTenantId(tenant);
                try{
                    new TransactionTemplate(transactionManager).executeWithoutResult(status->{
                        jdbc.queryForObject("select id from patient_records where tenant_id=? and id=? for update",
                            UUID.class,tenant,source);
                        sourceLocked.countDown();
                        await(writeAttempting);
                        jdbc.update("""
                          update patient_records set record_status='MERGED',merged_into_patient_id=?
                           where tenant_id=? and id=?
                          """,survivor,tenant,source);
                    });
                }finally{TenantContext.clear();}
            });
            Future<Boolean> competingWrite=pool.submit(()->{
                if(!sourceLocked.await(5,TimeUnit.SECONDS)) return false;
                TenantContext.setTenantId(tenant);
                try{
                    try{
                        new TransactionTemplate(transactionManager).executeWithoutResult(status->{
                            writeAttempting.countDown();
                            jdbc.update("""
                              insert into patient_identifiers(tenant_id,facility_id,patient_id,identifier_type,
                                assigning_authority,identifier_value,normalized_value)
                              values(?,?,?,'NATIONAL_ID','TEST',?,?)
                              """,tenant,facility,source,"racing-id-"+source,"RACING-"+source);
                        });
                        return false;
                    }catch(DataAccessException expected){return true;}
                }finally{TenantContext.clear();}
            });
            merge.get(10,TimeUnit.SECONDS);
            assertTrue(competingWrite.get(10,TimeUnit.SECONDS),
                "A patient-linked write must not commit against the source after merge completion");
        }finally{pool.shutdownNow();}
    }

    private static void await(CountDownLatch latch){
        try{
            if(!latch.await(5,TimeUnit.SECONDS)) throw new IllegalStateException("Timed out waiting for concurrent test operation");
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
    }

    private void insertPatient(UUID tenant,UUID facility,UUID actor,UUID id,String mrn){
        jdbc.update("""
          insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,
            created_by,country_code,preferred_language)
          values(?,?,?,?,'Synthetic','Patient',?,'RW','en')
          """,id,tenant,facility,mrn,actor);
    }
}
