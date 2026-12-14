package rw.medhub.platform.tenant;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import org.springframework.dao.DataAccessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
class TenantRlsIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void rowLevelSecurityHidesFacilityRowsOutsideSelectedTenant() {
        UUID tenantId = UUID.randomUUID();
        UUID facilityId = UUID.randomUUID();
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);

        try {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("""
                        insert into organizations (id, legal_name, display_name, status)
                        values (?, 'MedHub test tenant', 'RLS test tenant', 'ACTIVE')
                        """, tenantId);
                jdbcTemplate.update("""
                        insert into facilities (id, tenant_id, code, name, facility_type)
                        values (?, ?, 'RLS-TEST', 'RLS test facility', 'CLINIC')
                        """, facilityId, tenantId);

                assertEquals(1, jdbcTemplate.queryForObject(
                        "select count(*) from facilities where id = ?",
                        Integer.class, facilityId));
            });

            TenantContext.clear();
            transactions.executeWithoutResult(status -> assertEquals(0,
                    jdbcTemplate.queryForObject(
                            "select count(*) from facilities where id = ?",
                            Integer.class, facilityId)));

            assertThrows(DataAccessException.class, () ->
                    transactions.executeWithoutResult(status -> jdbcTemplate.update("""
                            insert into facilities (id, tenant_id, code, name, facility_type)
                            values (?, ?, 'NO-TENANT', 'Should be rejected', 'CLINIC')
                            """, UUID.randomUUID(), tenantId)));

            TenantContext.setTenantId(UUID.randomUUID());
            transactions.executeWithoutResult(status -> assertEquals(0,
                    jdbcTemplate.queryForObject(
                            "select count(*) from facilities where id = ?",
                            Integer.class, facilityId)));

            assertThrows(DataAccessException.class, () ->
                    transactions.executeWithoutResult(status -> jdbcTemplate.update("""
                            insert into facilities (id, tenant_id, code, name, facility_type)
                            values (?, ?, 'CROSS-TENANT', 'Should be rejected', 'CLINIC')
                            """, UUID.randomUUID(), tenantId)));
        } finally {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("delete from facilities where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from organizations where id = ?", tenantId);
            });
            TenantContext.clear();
        }
    }
}
