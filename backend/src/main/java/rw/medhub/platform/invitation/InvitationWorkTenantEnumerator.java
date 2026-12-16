package rw.medhub.platform.invitation;

import java.util.List;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Trusted control-plane lookup for tenants with due invitation work.
 *
 * The database grants execution only to medhub_worker. The function returns
 * tenant identifiers, never invitation details, recipients or encrypted data.
 */
@Service
@Profile("worker")
public class InvitationWorkTenantEnumerator {

    private final JdbcTemplate jdbcTemplate;

    public InvitationWorkTenantEnumerator(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<UUID> findTenantsWithWork(int limit) {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Tenant work batch limit must be between 1 and 100");
        }
        return jdbcTemplate.query(
                "select tenant_id from medhub_list_invitation_work_tenants(?)",
                (rs, rowNum) -> rs.getObject("tenant_id", UUID.class),
                limit);
    }
}
