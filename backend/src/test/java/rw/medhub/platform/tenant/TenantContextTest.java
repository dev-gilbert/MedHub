package rw.medhub.platform.tenant;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TenantContextTest {

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void storesTenantForCurrentRequestThread() {
        UUID tenantId = UUID.randomUUID();

        TenantContext.setTenantId(tenantId);

        assertEquals(tenantId, TenantContext.getTenantId());
    }

    @Test
    void clearRemovesTenantFromCurrentRequestThread() {
        TenantContext.setTenantId(UUID.randomUUID());

        TenantContext.clear();

        assertNull(TenantContext.getTenantId());
    }
}
