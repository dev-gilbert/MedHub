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

class LaboratoryServiceTest {
    private final JdbcTemplate db=mock(JdbcTemplate.class);
    private final MedHubAuthorization auth=mock(MedHubAuthorization.class);
    private final AuditEventService audit=mock(AuditEventService.class);
    private final LaboratoryService lab=new LaboratoryService(db,auth,audit);
    @AfterEach void clear() { TenantContext.clear(); }
    @Test void allOperationsRequireDedicatedPermissionBeforeDatabaseAccess() {
        UUID f=UUID.randomUUID(), id=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class,()->lab.register(f,id));
        assertThrows(AccessDeniedException.class,()->lab.worklist(f));
        assertThrows(AccessDeniedException.class,()->lab.specimen(f,id,"COLLECT","sample"));
        assertThrows(AccessDeniedException.class,()->lab.draft(f,id,"synthetic"));
        assertThrows(AccessDeniedException.class,()->lab.verify(f,id));
        assertThrows(AccessDeniedException.class,()->lab.results(f,id));
        verifyNoInteractions(db,audit);
    }
    @Test void missingTenantFailsClosed() {
        TenantContext.clear();
        assertThrows(AccessDeniedException.class,()->lab.worklist(UUID.randomUUID()));
        verifyNoInteractions(db,audit,auth);
    }
}
