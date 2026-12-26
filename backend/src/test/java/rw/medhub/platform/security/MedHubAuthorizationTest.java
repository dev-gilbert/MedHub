package rw.medhub.platform.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;

class MedHubAuthorizationTest {

    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final MedHubAuthorization authorization = new MedHubAuthorization(jdbcTemplate);

    @AfterEach
    void clearSecurityAndTenantContext() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void deniesWhenTenantContextIsMissing() {
        assertFalse(authorization.hasPermission(null, "patient.read"));
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void deniesWhenAuthenticationIsMissing() {
        TenantContext.setTenantId(UUID.randomUUID());

        assertFalse(authorization.hasPermission(null, "patient.read"));
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void deniesBlankPermissionKeysBeforeDatabaseAccess() {
        TenantContext.setTenantId(UUID.randomUUID());

        assertFalse(authorization.hasPermission(null, "  "));
        verifyNoInteractions(jdbcTemplate);
    }
}
