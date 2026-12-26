package rw.medhub.outpatient;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
class TriageProtocolGovernanceIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @AfterEach
    void clearTenant() { TenantContext.clear(); }

    @Test
    void protocolRequiresIndependentApprovalAndApprovedDefinitionIsImmutable() {
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID();
        UUID author=UUID.randomUUID(),approver=UUID.randomUUID();
        UUID protocol=UUID.randomUUID();
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try {
            TenantContext.setTenantId(tenant);
            tx.executeWithoutResult(status->{
                jdbc.update("""
                  insert into organizations(id,legal_name,display_name,status)
                  values(?,'Triage governance test','Triage governance test','ACTIVE')
                  """,tenant);
                jdbc.update("""
                  insert into facilities(id,tenant_id,code,name,facility_type)
                  values(?,?,?,'Triage governance facility','CLINIC')
                  """,facility,tenant,"TRIAGE-"+tenant.toString().substring(0,8));
                jdbc.update("""
                  insert into app_users(id,identity_issuer,identity_subject,status)
                  values(?,'https://triage.test',?,'ACTIVE'),(?,'https://triage.test',?,'ACTIVE')
                  """,author,"author-"+author,approver,"approver-"+approver);
                jdbc.update("""
                  insert into facility_triage_protocols(
                    id,tenant_id,facility_id,protocol_code,protocol_version,display_name,
                    acuity_codes,status,effective_from,change_reason,created_by
                  ) values(?,?,?,?,?,?,'["RED","GREEN"]'::jsonb,'DRAFT',?,?,?)
                  """,protocol,tenant,facility,"FACILITY_TRIAGE","1","Facility triage protocol",
                  LocalDate.now(),"Approved by clinical governance",author);
            });

            assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->
                jdbc.update("""
                  update facility_triage_protocols set status='APPROVED',approved_by=?,approved_at=now()
                   where tenant_id=? and facility_id=? and id=?
                  """,author,tenant,facility,protocol)));

            tx.executeWithoutResult(status->jdbc.update("""
              update facility_triage_protocols set status='APPROVED',approved_by=?,approved_at=now()
               where tenant_id=? and facility_id=? and id=? and status='DRAFT'
              """,approver,tenant,facility,protocol));
            assertEquals("APPROVED",tx.execute(status->jdbc.queryForObject("""
              select status from facility_triage_protocols where tenant_id=? and facility_id=? and id=?
              """,String.class,tenant,facility,protocol)));

            assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->
                jdbc.update("""
                  update facility_triage_protocols set acuity_codes='["RED","YELLOW"]'::jsonb
                   where tenant_id=? and facility_id=? and id=?
                  """,tenant,facility,protocol)));

            tx.executeWithoutResult(status->jdbc.update("""
              update facility_triage_protocols set status='RETIRED',retired_by=?,retired_at=now(),
                retirement_reason='Superseded by approved version 2'
               where tenant_id=? and facility_id=? and id=?
              """,approver,tenant,facility,protocol));
            assertEquals("RETIRED",tx.execute(status->jdbc.queryForObject("""
              select status from facility_triage_protocols where tenant_id=? and facility_id=? and id=?
              """,String.class,tenant,facility,protocol)));

            TenantContext.setTenantId(UUID.randomUUID());
            assertEquals(Integer.valueOf(0),tx.execute(status->jdbc.queryForObject("""
              select count(*) from facility_triage_protocols where id=?
              """,Integer.class,protocol)));
        } finally {
            TenantContext.setTenantId(tenant);
            tx.executeWithoutResult(status->{
                jdbc.update("delete from facility_triage_protocols where tenant_id=?",tenant);
                jdbc.update("delete from facilities where tenant_id=?",tenant);
                jdbc.update("delete from organizations where id=?",tenant);
                jdbc.update("delete from app_users where id in (?,?)",author,approver);
            });
            TenantContext.clear();
        }
    }
}
