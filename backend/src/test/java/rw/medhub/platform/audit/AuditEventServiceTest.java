package rw.medhub.platform.audit;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import rw.medhub.platform.tenant.TenantContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;

class AuditEventServiceTest {

    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final AuditEventService service = new AuditEventService(jdbcTemplate, new ObjectMapper());

    @AfterEach
    void clearContexts() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void refusesToWriteWithoutTenantContext() {
        assertThrows(IllegalStateException.class, () -> service.record(
                "organization.created", "organization", UUID.randomUUID().toString(),
                AuditEventService.Outcome.SUCCESS, null, null, null, null));
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void refusesToWriteWithoutOidcAuthentication() {
        TenantContext.setTenantId(UUID.randomUUID());
        assertThrows(IllegalStateException.class, () -> service.record(
                "organization.created", "organization", UUID.randomUUID().toString(),
                AuditEventService.Outcome.SUCCESS, null, null, null, null));
        verifyNoInteractions(jdbcTemplate);
    }
}
