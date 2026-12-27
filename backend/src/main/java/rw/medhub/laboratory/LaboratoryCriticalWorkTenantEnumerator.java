package rw.medhub.laboratory;

import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Trusted control-plane lookup; returns tenant IDs only. */
@Service
@Profile("worker")
public class LaboratoryCriticalWorkTenantEnumerator {
    private final JdbcTemplate db;
    public LaboratoryCriticalWorkTenantEnumerator(JdbcTemplate db) { this.db=db; }
    public List<UUID> findTenantsWithWork(int limit) {
        if(limit<1 || limit>100) throw new IllegalArgumentException("Tenant work batch limit must be between 1 and 100");
        return db.query("select tenant_id from medhub_list_lab_critical_work_tenants(?)",
            (rs,row)->rs.getObject("tenant_id",UUID.class),limit);
    }
}
