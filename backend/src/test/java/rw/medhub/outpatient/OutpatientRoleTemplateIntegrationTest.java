package rw.medhub.outpatient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class OutpatientRoleTemplateIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @AfterEach void clearTenant(){TenantContext.clear();}

    @Test
    void onboardingOwnerSeedsLeastPrivilegeOutpatientRolesAndAppointmentPermissions() {
        UUID tenant=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        try {
            tx.executeWithoutResult(status->{
                jdbc.update("""
                  insert into organizations(id,legal_name,display_name,status)
                  values(?,'Outpatient roles test','Outpatient roles test','ACTIVE')
                  """,tenant);
                jdbc.update("""
                  insert into tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
                  values(?,'ORGANIZATION_OWNER','Organization Owner','Tenant owner','ORGANIZATION',true,true)
                  """,tenant);
                jdbc.update("""
                  insert into tenant_roles(tenant_id,role_key,display_name,description,scope,is_system_template,is_active)
                  values(?,'FACILITY_ADMIN','Facility Administrator','Facility administrator','FACILITY',true,true)
                  """,tenant);
            });

            Set<String> roles=tx.execute(status->jdbc.queryForList("""
              select role_key from tenant_roles where tenant_id=?
              """,String.class,tenant).stream().collect(Collectors.toSet()));
            assertTrue(roles.containsAll(Set.of("ORGANIZATION_OWNER","FACILITY_ADMIN","RECEPTIONIST",
                "TRIAGE_NURSE","CLINICIAN","CASHIER","CLINICAL_GOVERNANCE")));

            assertPermission(tx,tenant,"RECEPTIONIST","patient.register");
            assertPermission(tx,tenant,"RECEPTIONIST","appointment.manage");
            assertPermission(tx,tenant,"RECEPTIONIST","queue.manage");
            assertPermission(tx,tenant,"TRIAGE_NURSE","triage.record");
            assertPermission(tx,tenant,"TRIAGE_NURSE","triage.handoff.acknowledge");
            assertPermission(tx,tenant,"CLINICIAN","encounter.close");
            assertPermission(tx,tenant,"CLINICIAN","order.authorize");
            assertPermission(tx,tenant,"CASHIER","payment.collect");
            assertPermission(tx,tenant,"CLINICAL_GOVERNANCE","triage.protocol.approve");
            assertPermission(tx,tenant,"ORGANIZATION_OWNER","role.assign.clinical_templates");
            assertPermission(tx,tenant,"FACILITY_ADMIN","role.assign.operational_templates");
            assertDenied(tx,tenant,"FACILITY_ADMIN","role.assign.clinical_templates");
            assertDenied(tx,tenant,"RECEPTIONIST","order.create");
        } finally {
            TenantContext.setTenantId(tenant);
            tx.executeWithoutResult(status->{
                jdbc.update("delete from tenant_role_permissions where tenant_id=?",tenant);
                jdbc.update("delete from tenant_roles where tenant_id=?",tenant);
                jdbc.update("delete from organizations where id=?",tenant);
            });
            TenantContext.clear();
        }
    }

    private void assertPermission(TransactionTemplate tx,UUID tenant,String role,String permission) {
        Integer count=tx.execute(status->jdbc.queryForObject("""
          select count(*) from tenant_role_permissions rp
            join tenant_roles r on r.tenant_id=rp.tenant_id and r.id=rp.role_id
           where r.tenant_id=? and r.role_key=? and rp.permission_key=?
          """,Integer.class,tenant,role,permission));
        assertEquals(Integer.valueOf(1),count,role+" should have "+permission);
    }

    private void assertDenied(TransactionTemplate tx,UUID tenant,String role,String permission) {
        Integer count=tx.execute(status->jdbc.queryForObject("""
          select count(*) from tenant_role_permissions rp
            join tenant_roles r on r.tenant_id=rp.tenant_id and r.id=rp.role_id
           where r.tenant_id=? and r.role_key=? and rp.permission_key=?
          """,Integer.class,tenant,role,permission));
        assertEquals(Integer.valueOf(0),count,role+" must not have "+permission);
    }
}
