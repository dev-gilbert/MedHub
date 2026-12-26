package rw.medhub.reporting;

import static org.junit.jupiter.api.Assertions.assertThrows;
import java.time.OffsetDateTime;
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

/** PostgreSQL integration coverage for immutable export download audit events. */
@SpringBootTest
class ReportExportAuditIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @AfterEach void clearTenant(){TenantContext.clear();}

    @Test void downloadAuditEventsCannotBeUpdatedOrDeleted(){
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID();
        UUID export=UUID.randomUUID(),event=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try{
            tx.executeWithoutResult(status->{
                jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                    tenant,"Export audit test","Export audit test");
                jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Export audit test','CLINIC')",
                    facility,tenant,"EXP-"+tenant.toString().substring(0,8));
                jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://export.test',?,'ACTIVE')",
                    actor,"actor-"+actor);
                jdbc.update("""
                  insert into report_export_requests(id,tenant_id,facility_id,requested_by,report_type,purpose,
                    requested_format,allowed_columns,policy_version,status,object_key,checksum_sha256,generated_at,expires_at)
                  values(?,?,?,?,'PATIENT_DIRECTORY','Synthetic audit immutability test','CSV',ARRAY['MRN'],
                    'test-v1','READY','synthetic/private.csv',repeat('a',64),now(),now()+interval '1 hour')
                  """,export,tenant,facility,actor);
                jdbc.update("""
                  insert into report_export_download_events(id,tenant_id,facility_id,export_id,downloaded_by,outcome,reason_code)
                  values(?,?,?, ?,?,'SUCCESS','TEST')
                  """,event,tenant,facility,export,actor);
            });
            assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->
                jdbc.update("update report_export_download_events set outcome='DENIED' where tenant_id=? and id=?",tenant,event)));
            assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->
                jdbc.update("delete from report_export_download_events where tenant_id=? and id=?",tenant,event)));
        }finally{TenantContext.clear();}
    }
}
