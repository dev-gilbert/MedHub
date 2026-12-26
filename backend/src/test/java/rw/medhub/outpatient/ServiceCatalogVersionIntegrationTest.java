package rw.medhub.outpatient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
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

@SpringBootTest
class ServiceCatalogVersionIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @AfterEach void clearTenant(){TenantContext.clear();}

    @Test
    void tariffVersionsAreImmutableAndTenantScoped() {
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),service=UUID.randomUUID();
        TransactionTemplate tx=new TransactionTemplate(transactionManager);
        TenantContext.setTenantId(tenant);
        tx.executeWithoutResult(status->{
            jdbc.update("""
              insert into organizations(id,legal_name,display_name,status)
              values(?,'Tariff version test','Tariff version test','ACTIVE')
              """,tenant);
            jdbc.update("""
              insert into facilities(id,tenant_id,code,name,facility_type)
              values(?,?,?,'Tariff test clinic','CLINIC')
              """,facility,tenant,"TARIFF-"+tenant.toString().substring(0,8));
            jdbc.update("""
              insert into service_catalog(id,tenant_id,facility_id,service_code,display_name,category,
                default_price,currency,billing_policy,requires_order,is_active,effective_from)
              values(?,?,?,'CONSULT-01','Consultation','CONSULTATION',100,'RWF','PREPAID',true,true,current_date)
              """,service,tenant,facility);
            jdbc.update("""
              insert into service_catalog_versions(tenant_id,facility_id,service_id,version_number,
                service_code,display_name,category,default_price,currency,billing_policy,requires_order,
                effective_from,change_reason)
              values(?,?,?,1,'CONSULT-01','Consultation','CONSULTATION',100,'RWF','PREPAID',true,now(),'BASELINE')
              """,tenant,facility,service);
        });

        UUID firstVersion=tx.execute(status->jdbc.queryForObject("""
          select id from service_catalog_versions where tenant_id=? and facility_id=? and service_id=? and version_number=1
          """,UUID.class,tenant,facility,service));
        tx.executeWithoutResult(status->jdbc.update("""
          update service_catalog_versions set effective_until=now()
           where tenant_id=? and facility_id=? and id=?
          """,tenant,facility,firstVersion));
        UUID secondVersion=tx.execute(status->jdbc.queryForObject("""
          insert into service_catalog_versions(tenant_id,facility_id,service_id,version_number,
            service_code,display_name,category,default_price,currency,billing_policy,requires_order,
            effective_from,change_reason)
          values(?,?,?,2,'CONSULT-01','Consultation','CONSULTATION',125,'RWF','PREPAID',true,now(),'Tariff adjustment')
          returning id
          """,UUID.class,tenant,facility,service));

        assertThrows(DataAccessException.class,()->tx.executeWithoutResult(status->jdbc.update("""
          update service_catalog_versions set default_price=150
           where tenant_id=? and facility_id=? and id=?
          """,tenant,facility,secondVersion)));
        assertEquals(Integer.valueOf(2),tx.execute(status->jdbc.queryForObject("""
          select count(*) from service_catalog_versions where tenant_id=? and facility_id=? and service_id=?
          """,Integer.class,tenant,facility,service)));

        TenantContext.setTenantId(UUID.randomUUID());
        assertEquals(Integer.valueOf(0),tx.execute(status->jdbc.queryForObject("""
          select count(*) from service_catalog_versions where service_id=?
          """,Integer.class,service)));
    }
}
