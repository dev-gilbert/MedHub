package rw.medhub.platform.tenant;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TenantMembershipVerifier {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public TenantMembershipVerifier(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setReadOnly(true);
    }

    public boolean isActiveMember(UUID tenantId, String issuer, String subject) {
        if (tenantId == null || issuer == null || subject == null) {
            return false;
        }

        Boolean member = transactionTemplate.execute(status -> {
            // This is a membership bootstrap check, scoped to the requested tenant.
            jdbcTemplate.queryForObject(
                    "select set_config('app.tenant_id', ?, true)",
                    String.class,
                    tenantId.toString());

            Integer count = jdbcTemplate.queryForObject("""
                    select count(*)
                    from tenant_memberships membership
                    join app_users app_user on app_user.id = membership.user_id
                    join organizations organization on organization.id = membership.tenant_id
                    where membership.tenant_id = ?
                      and membership.membership_status = 'ACTIVE'
                      and app_user.status = 'ACTIVE'
                      and app_user.identity_issuer = ?
                      and app_user.identity_subject = ?
                      and organization.status = 'ACTIVE'
                    """, Integer.class, tenantId, issuer, subject);
            return count != null && count == 1;
        });

        return Boolean.TRUE.equals(member);
    }
}
