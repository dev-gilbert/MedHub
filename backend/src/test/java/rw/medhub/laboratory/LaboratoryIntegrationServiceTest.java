package rw.medhub.laboratory;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class LaboratoryIntegrationServiceTest {
    private final JdbcTemplate db=mock(JdbcTemplate.class);
    private final MedHubAuthorization auth=mock(MedHubAuthorization.class);
    private final AuditEventService audit=mock(AuditEventService.class);
    private final LaboratoryIntegrationService service=new LaboratoryIntegrationService(db,auth,audit);

    @AfterEach void clearTenant() { TenantContext.clear(); }

    @Test void adapterConfigurationRequiresIntegrationPermission() {
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class,
            ()->service.registerAdapter(facility,"ANALYZER_A","Analyzer A"));
        assertThrows(AccessDeniedException.class,
            ()->service.mapCode(facility,UUID.randomUUID(),"CBC",UUID.randomUUID()));
        verifyNoInteractions(db,audit);
    }

    @Test void intakeRequiresLaboratoryEntryPermission() {
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        var message=new LaboratoryIntegrationService.AnalyzerMessage(UUID.randomUUID(),
            "msg-1","specimen-1","HB","12.4","g/dL",null);
        assertThrows(AccessDeniedException.class,()->service.ingest(facility,message));
        verifyNoInteractions(db,audit);
    }

    @Test void reviewRequiresIndependentVerificationPermission() {
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class,
            ()->service.decide(facility,UUID.randomUUID(),true,"Reviewed synthetic result"));
        verifyNoInteractions(db,audit);
    }

    @Test void missingTenantFailsClosedBeforeAuthorizationOrDatabaseAccess() {
        TenantContext.clear();
        assertThrows(AccessDeniedException.class,
            ()->service.reviewQueue(UUID.randomUUID()));
        verifyNoInteractions(db,audit,auth);
    }
}
