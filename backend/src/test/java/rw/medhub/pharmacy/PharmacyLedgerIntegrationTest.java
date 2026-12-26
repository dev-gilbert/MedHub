package rw.medhub.pharmacy;

import java.util.UUID;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import rw.medhub.platform.tenant.TenantContext;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class PharmacyLedgerIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @AfterEach void clear(){TenantContext.clear();}
    @Test void ledgerIsImmutableAndTenantIsolated() {
        UUID t=UUID.randomUUID(), f=UUID.randomUUID(), u=UUID.randomUUID(), m=UUID.randomUUID(), l=UUID.randomUUID();
        TenantContext.setTenantId(t);
        TransactionTemplate tx=new TransactionTemplate(manager);
        tx.executeWithoutResult(s->{
            db.update("insert into organizations(id,legal_name,display_name,status) values(?,'Synthetic pharmacy','Synthetic pharmacy','ACTIVE')",t);
            db.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,'TEST','Synthetic clinic','CLINIC')",f,t);
            db.update("insert into app_users(id,identity_issuer,identity_subject) values(?,'test-pharmacy',?)",u,u.toString());
            db.update("insert into pharmacy_medications(id,tenant_id,facility_id,code,name,strength,unit,created_by) values(?,?,?,'TEST','Synthetic medicine','test','unit',?)",m,t,f,u);
            db.update("insert into pharmacy_lots(id,tenant_id,facility_id,medication_id,lot_number,expiry_date) values(?,?,?,?,'LOT-1',current_date+30)",l,t,f,m);
            db.update("insert into pharmacy_movements(tenant_id,facility_id,lot_id,kind,quantity,reason,idempotency_key,created_by) values(?,?,?,'RECEIPT',10,'Synthetic receipt','receipt-1',?)",t,f,l,u);
        });
        assertEquals(new BigDecimal("10.000"),tx.execute(s->db.queryForObject("select quantity from pharmacy_movements where tenant_id=? and lot_id=?",BigDecimal.class,t,l)));
        assertThrows(DataAccessException.class,()->tx.executeWithoutResult(s->db.update("update pharmacy_movements set quantity=20 where tenant_id=? and lot_id=?",t,l)));
        assertThrows(DataAccessException.class,()->tx.executeWithoutResult(s->db.update("delete from pharmacy_movements where tenant_id=? and lot_id=?",t,l)));
        TenantContext.setTenantId(UUID.randomUUID());
        assertEquals(Integer.valueOf(0),tx.execute(s->db.queryForObject("select count(*) from pharmacy_movements where lot_id=?",Integer.class,l)));
    }
}
