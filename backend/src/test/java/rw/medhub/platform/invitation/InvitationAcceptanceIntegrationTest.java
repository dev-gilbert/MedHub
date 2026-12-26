package rw.medhub.platform.invitation;

import java.time.Instant;
import java.util.UUID;

import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.tenant.TenantContext;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@SpringBootTest
class InvitationAcceptanceIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private InvitationAcceptanceService acceptanceService;

    @Autowired
    private InvitationTokenService tokenService;

    @MockitoBean
    private AuditEventService auditEventService;

    @Test
    void verifiedIdentityAcceptsGrantExactlyOnceAndTenantContextIsCleared() {
        UUID tenantId = UUID.randomUUID();
        UUID inviterUserId = UUID.randomUUID();
        UUID inviterMembershipId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        String issuer = "https://identity.example.test";
        String inviterSubject = "inviter-" + UUID.randomUUID();
        String inviteeSubject = "invitee-" + UUID.randomUUID();
        String invitedEmail = "invitee-" + UUID.randomUUID() + "@example.test";
        String rawToken = tokenService.generateToken();
        String tokenHash = tokenService.hashToken(rawToken);
        String remoteAddress = "198.51.100.44";
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("synthetic-access-token")
                .header("alg", "none")
                .issuer(issuer)
                .subject(inviteeSubject)
                .issuedAt(now.minusSeconds(5))
                .expiresAt(now.plusSeconds(300))
                .claim("email", invitedEmail)
                .claim("email_verified", true)
                .claim("name", "Synthetic Invitee")
                .build();
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);

        try {
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("""
                        insert into organizations (id, legal_name, display_name, status)
                        values (?, 'Acceptance test tenant', 'Acceptance tenant', 'ACTIVE')
                        """, tenantId);
                jdbcTemplate.update("""
                        insert into app_users (id, identity_issuer, identity_subject, status)
                        values (?, ?, ?, 'ACTIVE')
                        """, inviterUserId, issuer, inviterSubject);
                jdbcTemplate.update("""
                        insert into tenant_memberships (id, tenant_id, user_id, membership_status)
                        values (?, ?, ?, 'ACTIVE')
                        """, inviterMembershipId, tenantId, inviterUserId);
                jdbcTemplate.update("""
                        insert into tenant_roles (id, tenant_id, role_key, display_name, scope)
                        values (?, ?, 'acceptance_test', 'Acceptance test role', 'ORGANIZATION')
                        """, roleId, tenantId);
                jdbcTemplate.update("""
                        insert into tenant_role_permissions (tenant_id, role_id, permission_key)
                        values (?, ?, 'patient.read')
                        """, tenantId, roleId);
                jdbcTemplate.update("""
                        insert into tenant_invitations (
                            tenant_id, invited_email, token_hash, invited_by_membership_id,
                            invited_role_id, expires_at
                        ) values (?, ?, ?, ?, ?, now() + interval '1 hour')
                        """, tenantId, invitedEmail, tokenHash, inviterMembershipId, roleId);
            });
            TenantContext.clear();

            SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

            InvitationAcceptanceService.AcceptanceOutcome outcome =
                    acceptanceService.acceptDetailed(rawToken, jwt, remoteAddress);
            assertEquals(InvitationAcceptanceService.AcceptanceResult.ACCEPTED, outcome.result());
            assertEquals(tenantId, outcome.tenantId());
            assertNull(TenantContext.getTenantId());

            assertEquals(InvitationAcceptanceService.AcceptanceResult.INVALID,
                    acceptanceService.accept(rawToken, jwt, remoteAddress));

            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                assertEquals(1, jdbcTemplate.queryForObject("""
                        select count(*)
                          from tenant_memberships membership
                          join app_users app_user on app_user.id = membership.user_id
                         where membership.tenant_id = ?
                           and app_user.identity_issuer = ?
                           and app_user.identity_subject = ?
                           and membership.membership_status = 'ACTIVE'
                        """, Integer.class, tenantId, issuer, inviteeSubject));
                assertEquals(1, jdbcTemplate.queryForObject("""
                        select count(*)
                          from membership_role_assignments assignment
                         where assignment.tenant_id = ?
                           and assignment.role_id = ?
                           and assignment.revoked_at is null
                        """, Integer.class, tenantId, roleId));
                assertEquals("ACCEPTED", jdbcTemplate.queryForObject("""
                        select status from tenant_invitations
                         where tenant_id = ? and token_hash = ?
                        """, String.class, tenantId, tokenHash));
            });
        } finally {
            SecurityContextHolder.clearContext();
            TenantContext.setTenantId(tenantId);
            transactions.executeWithoutResult(status -> {
                jdbcTemplate.update("delete from tenant_invitations where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from membership_role_assignments where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_role_permissions where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_memberships where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from tenant_roles where tenant_id = ?", tenantId);
                jdbcTemplate.update("delete from organizations where id = ?", tenantId);
                jdbcTemplate.update("delete from app_users where identity_issuer = ? and identity_subject in (?, ?)",
                        issuer, inviterSubject, inviteeSubject);
            });
            TenantContext.clear();
        }
    }
}
