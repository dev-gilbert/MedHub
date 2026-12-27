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

class LaboratoryCriticalEscalationServiceTest {
    private final JdbcTemplate db=mock(JdbcTemplate.class);
    private final MedHubAuthorization auth=mock(MedHubAuthorization.class);
    private final AuditEventService audit=mock(AuditEventService.class);
    private final LaboratoryCriticalEscalationService service=
        new LaboratoryCriticalEscalationService(db,auth,audit);

    @AfterEach void clearTenant() { TenantContext.clear(); }

    @Test void policyManagementRequiresDedicatedPermission() {
        TenantContext.setTenantId(UUID.randomUUID());
        UUID facility=UUID.randomUUID();
        assertThrows(AccessDeniedException.class,()->service.createPolicy(facility,15,15,2));
        assertThrows(AccessDeniedException.class,
            ()->service.addRecipient(facility,UUID.randomUUID(),1,UUID.randomUUID()));
        assertThrows(AccessDeniedException.class,
            ()->service.approvePolicy(facility,UUID.randomUUID(),"Approved synthetic policy"));
        verifyNoInteractions(db,audit);
    }

    @Test void escalationInboxAndAcknowledgementRequireClinicalPermission() {
        TenantContext.setTenantId(UUID.randomUUID());
        UUID facility=UUID.randomUUID();
        assertThrows(AccessDeniedException.class,()->service.inbox(facility));
        assertThrows(AccessDeniedException.class,
            ()->service.acknowledge(facility,UUID.randomUUID(),"Reviewed synthetic escalation"));
        verifyNoInteractions(db,audit);
    }

    @Test void workerCannotProcessAnotherTenant() {
        TenantContext.setTenantId(UUID.randomUUID());
        assertThrows(IllegalStateException.class,
            ()->service.escalateDueForTenant(UUID.randomUUID(),10));
        verifyNoInteractions(db,audit,auth);
    }

    @Test void missingTenantFailsClosed() {
        TenantContext.clear();
        assertThrows(AccessDeniedException.class,()->service.inbox(UUID.randomUUID()));
        verifyNoInteractions(db,audit,auth);
    }
}
