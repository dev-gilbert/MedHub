package rw.medhub.patient;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.UUID;

import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;

class PatientServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MedHubAuthorization authorization = mock(MedHubAuthorization.class);
    private final AuditEventService audit = mock(AuditEventService.class);
    private final PatientService service = new PatientService(jdbc, authorization, audit);

    @AfterEach
    void cleanContext() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsPatientSearchWithoutTenantContext() {
        assertThrows(IllegalStateException.class,
            () -> service.search(UUID.randomUUID(), "Gilbert"));
        verifyNoInteractions(jdbc, authorization, audit);
    }

    @Test
    void rejectsPatientSearchWhenFacilityPermissionIsMissing() {
        UUID facilityId = UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facilityId, "patient.read")).thenReturn(false);

        assertThrows(AccessDeniedException.class,
            () -> service.search(facilityId, "Patient"));
        verifyNoInteractions(jdbc, audit);
    }

    @Test
    void requiresMeaningfulSearchTermBeforeDatabaseAccess() {
        UUID facilityId = UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facilityId, "patient.read")).thenReturn(true);

        assertThrows(IllegalArgumentException.class,
            () -> service.search(facilityId, " "));
        verifyNoInteractions(jdbc, audit);
    }
}
