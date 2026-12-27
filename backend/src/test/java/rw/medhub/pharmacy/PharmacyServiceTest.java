package rw.medhub.pharmacy;
import java.util.UUID;
import java.math.BigDecimal;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class PharmacyServiceTest {
    final JdbcTemplate db=mock(JdbcTemplate.class);
    final MedHubAuthorization auth=mock(MedHubAuthorization.class);
    final AuditEventService audit=mock(AuditEventService.class);
    final PharmacyService service=new PharmacyService(db,auth,audit);
    @AfterEach void clear(){TenantContext.clear();}
    @Test void allOperationsRequirePermission() {
        UUID f=UUID.randomUUID(),id=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class,()->service.catalog(f));
        assertThrows(AccessDeniedException.class,()->service.medication(f,"x","x","x","x"));
        assertThrows(AccessDeniedException.class,()->service.lot(f,id,"x",java.time.LocalDate.now()));
        assertThrows(AccessDeniedException.class,()->service.prescribe(f,id,id,id,BigDecimal.ONE,"1 tablet","ORAL","once daily","5 days","test"));
        assertThrows(AccessDeniedException.class,()->service.worklist(f));
        assertThrows(AccessDeniedException.class,()->service.review(f,id,true,"test"));
        assertThrows(AccessDeniedException.class,()->service.dispense(f,id,id,"key"));
        assertThrows(AccessDeniedException.class,()->service.stock(f,id,"RECEIPT",BigDecimal.ONE,"test","key"));
        assertThrows(AccessDeniedException.class,()->service.inventory(f));
        assertThrows(AccessDeniedException.class,()->service.ledger(f));
        verifyNoInteractions(db,audit);
    }
}
