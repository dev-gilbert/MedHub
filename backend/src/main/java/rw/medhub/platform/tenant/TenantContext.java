package rw.medhub.platform.tenant;

import java.util.UUID;

/**
 * Holds the tenant selected for the current synchronous request.
 * Always clear this context in a finally block. Do not use it for async work;
 * background jobs must establish their own explicit tenant context.
 */
public final class TenantContext {
    private static final ThreadLocal<UUID> CURRENT_TENANT = new ThreadLocal<>();

    private TenantContext() {
    }

    public static void setTenantId(UUID tenantId) {
        CURRENT_TENANT.set(tenantId);
    }

    public static UUID getTenantId() {
        return CURRENT_TENANT.get();
    }

    public static void clear() {
        CURRENT_TENANT.remove();
    }
}
