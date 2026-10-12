package com.bf.auth.multitenancy;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Quản lý ngữ cảnh định danh Tenant hiện tại theo từng Thread (ThreadLocal).
 * Cung cấp cơ chế Scoped Execution với try-finally đảm bảo an toàn, không rò rỉ context.
 */
public final class TenantContext {

    private static final ThreadLocal<UUID> CURRENT_TENANT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> SYSTEM_SCOPE = ThreadLocal.withInitial(() -> false);

    private TenantContext() {}

    public static void setTenantId(UUID tenantId) {
        CURRENT_TENANT.set(tenantId);
    }

    public static UUID getTenantId() {
        return CURRENT_TENANT.get();
    }

    public static boolean hasTenantId() {
        return CURRENT_TENANT.get() != null;
    }

    public static UUID requireTenantId() {
        UUID tenantId = CURRENT_TENANT.get();
        if (tenantId == null) {
            throw new IllegalStateException("Tenant context is missing for tenant-scoped operation");
        }
        return tenantId;
    }

    public static void setSystemScope(boolean systemScope) {
        SYSTEM_SCOPE.set(systemScope);
    }

    public static boolean isSystemScope() {
        return Boolean.TRUE.equals(SYSTEM_SCOPE.get());
    }

    public static void clear() {
        CURRENT_TENANT.remove();
        SYSTEM_SCOPE.remove();
    }

    public static <T> T executeAsSystem(Supplier<T> action) {
        Objects.requireNonNull(action, "Action must not be null");
        boolean prevScope = isSystemScope();
        try {
            setSystemScope(true);
            return action.get();
        } finally {
            setSystemScope(prevScope);
        }
    }

    public static void runAsSystem(Runnable action) {
        Objects.requireNonNull(action, "Action must not be null");
        executeAsSystem(() -> {
            action.run();
            return null;
        });
    }

    public static <T> T executeForTenant(UUID tenantId, Supplier<T> action) {
        Objects.requireNonNull(action, "Action must not be null");
        UUID prevTenant = getTenantId();
        try {
            setTenantId(tenantId);
            return action.get();
        } finally {
            if (prevTenant != null) {
                setTenantId(prevTenant);
            } else {
                CURRENT_TENANT.remove();
            }
        }
    }

    public static void runForTenant(UUID tenantId, Runnable action) {
        Objects.requireNonNull(action, "Action must not be null");
        executeForTenant(tenantId, () -> {
            action.run();
            return null;
        });
    }
}

