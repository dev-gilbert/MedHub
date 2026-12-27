package rw.medhub.outpatient;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@SpringBootTest
class QueueConcurrencyIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired OutpatientWorkflowService outpatient;
    @MockitoBean MedHubAuthorization authorization;

    private record Fixture(UUID tenant,UUID facility,UUID actor,UUID patient,UUID ticket) {}
    @AfterEach void clear(){TenantContext.clear();SecurityContextHolder.clearContext();}

    private Fixture fixture() {
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID(),
            department=UUID.randomUUID(),point=UUID.randomUUID(),patient=UUID.randomUUID(),ticket=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        new TransactionTemplate(manager).executeWithoutResult(tx->{
            db.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                tenant,"Synthetic queue concurrency","Synthetic queue concurrency");
            db.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Synthetic queue clinic','CLINIC')",
                facility,tenant,"QC-"+tenant.toString().substring(0,8));
            db.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://queue.test',?,'ACTIVE')",
                actor,"queue-user-"+actor);
            db.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE')",tenant,actor);
            db.update("insert into departments(id,tenant_id,facility_id,code,name,department_type) values(?,?,?,'GEN','General','CLINICAL')",
                department,tenant,facility);
            db.update("""
                insert into service_points(id,tenant_id,facility_id,department_id,code,name,service_point_type)
                values(?,?,?,?,'RECEPTION','Synthetic reception','RECEPTION')
                """,point,tenant,facility,department);
            db.update("""
                insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,created_by)
                values(?,?,?,?,'Synthetic','Queue',?)
                """,patient,tenant,facility,"QC-"+patient.toString().substring(0,12),actor);
            db.update("""
                insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason)
                values(?,?,?,?,'SYNTHETIC_RACE')
                """,tenant,facility,patient,actor);
            db.update("""
                insert into queue_tickets(id,tenant_id,facility_id,patient_id,service_point_id,ticket_number,created_by)
                values(?,?,?,?,?,'QC-001',?)
                """,ticket,tenant,facility,patient,point,actor);
        });
        when(authorization.hasPermission(any(),anyString())).thenReturn(true);
        return new Fixture(tenant,facility,actor,patient,ticket);
    }

    private void authenticate(Fixture f) {
        TenantContext.setTenantId(f.tenant());
        Jwt jwt=Jwt.withTokenValue("queue-"+UUID.randomUUID()).header("alg","none")
            .issuer("https://queue.test").subject("queue-user-"+f.actor())
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    private boolean call(Fixture f,CountDownLatch start) throws Exception {
        authenticate(f);
        try {
            start.await();
            outpatient.transitionQueue(f.facility(),f.ticket(),new OutpatientWorkflowService.QueueTransition("CALLED",null));
            return true;
        } catch(IllegalStateException conflict) {
            return false;
        } finally { TenantContext.clear();SecurityContextHolder.clearContext(); }
    }

    @Test void concurrentQueueCallCanOnlyCommitOnce() throws Exception {
        Fixture f=fixture();
        ExecutorService pool=Executors.newFixedThreadPool(2);
        CountDownLatch start=new CountDownLatch(1);
        try {
            Future<Boolean> a=pool.submit(()->call(f,start));
            Future<Boolean> b=pool.submit(()->call(f,start));
            start.countDown();
            int successes=(a.get(10,TimeUnit.SECONDS)?1:0)+(b.get(10,TimeUnit.SECONDS)?1:0);
            assertEquals(1,successes);
            TenantContext.setTenantId(f.tenant());
            assertEquals("CALLED",new TransactionTemplate(manager).execute(tx->db.queryForObject(
                "select status from queue_tickets where tenant_id=? and facility_id=? and id=?",
                String.class,f.tenant(),f.facility(),f.ticket())));
        } finally { pool.shutdownNow(); }
    }

    @Test void queueLifecycleRejectsTerminalReactivation() {
        Fixture f=fixture();authenticate(f);
        outpatient.transitionQueue(f.facility(),f.ticket(),new OutpatientWorkflowService.QueueTransition("CALLED",null));
        outpatient.transitionQueue(f.facility(),f.ticket(),new OutpatientWorkflowService.QueueTransition("IN_SERVICE",null));
        outpatient.transitionQueue(f.facility(),f.ticket(),new OutpatientWorkflowService.QueueTransition("COMPLETED",null));
        assertThrows(IllegalStateException.class,()->outpatient.transitionQueue(f.facility(),f.ticket(),
            new OutpatientWorkflowService.QueueTransition("WAITING",null)));
        TenantContext.setTenantId(f.tenant());
        assertEquals("COMPLETED",new TransactionTemplate(manager).execute(tx->db.queryForObject(
            "select status from queue_tickets where tenant_id=? and facility_id=? and id=?",
            String.class,f.tenant(),f.facility(),f.ticket())));
    }
}
