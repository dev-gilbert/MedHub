package rw.medhub.pharmacy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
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

class PharmacySupplyServiceTest {
    private final JdbcTemplate db=mock(JdbcTemplate.class);
    private final MedHubAuthorization auth=mock(MedHubAuthorization.class);
    private final AuditEventService audit=mock(AuditEventService.class);
    private final PharmacySupplyService service=new PharmacySupplyService(db,auth,audit);

    @AfterEach void clearTenant(){TenantContext.clear();}

    @Test void allSupplyAndInventoryMutationsRequireDedicatedPermissionBeforeDatabaseAccess() {
        UUID tenant=UUID.randomUUID(), source=UUID.randomUUID(), destination=UUID.randomUUID();
        UUID id=UUID.randomUUID(), lot=UUID.randomUUID(), medication=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        when(auth.hasPermission(any(UUID.class),anyString())).thenReturn(false);

        assertThrows(AccessDeniedException.class,()->service.supplier(source,"SUP-1","Synthetic supplier",null,null));
        assertThrows(AccessDeniedException.class,()->service.purchaseOrder(source,id,"PO-1",
            List.of(new PharmacySupplyService.PurchaseLine(medication,BigDecimal.ONE,BigDecimal.ZERO))));
        assertThrows(AccessDeniedException.class,()->service.approvePurchaseOrder(source,id));
        assertThrows(AccessDeniedException.class,()->service.receive(source,id,"GRN-1","receipt-1",
            List.of(new PharmacySupplyService.ReceiptLine(id,"LOT-1",LocalDate.now().plusDays(10),BigDecimal.ONE))));
        assertThrows(AccessDeniedException.class,()->service.transfer(source,destination,lot,BigDecimal.ONE,"transfer-1"));
        assertThrows(AccessDeniedException.class,()->service.stocktake(source,"COUNT-1","stocktake-1",
            List.of(new PharmacySupplyService.StocktakeLine(lot,BigDecimal.ONE))));
        assertThrows(AccessDeniedException.class,()->service.reconcile(source));
        assertThrows(AccessDeniedException.class,()->service.suppliers(source));
        assertThrows(AccessDeniedException.class,()->service.purchaseOrders(source));
        assertThrows(AccessDeniedException.class,()->service.purchaseOrderLines(source,id));

        verifyNoInteractions(db,audit);
    }

    @Test void missingTenantFailsClosed() {
        TenantContext.clear();
        assertThrows(AccessDeniedException.class,()->service.suppliers(UUID.randomUUID()));
        assertThrows(AccessDeniedException.class,()->service.reconcile(UUID.randomUUID()));
        verifyNoInteractions(db,audit,auth);
    }
}
