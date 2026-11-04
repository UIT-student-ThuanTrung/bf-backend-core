package com.bf.common.multitenancy;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Quản lý ngữ cảnh định danh Tenant và Branch hiện tại theo từng Thread (ThreadLocal).
 * <p>
 * Cung cấp cơ chế Scoped Execution với try-finally đảm bảo an toàn,
 * không rò rỉ context giữa các request.
 * <p>
 * Thiết kế theo pattern tương tự {@code SecurityContextHolder} của Spring Security.
 * Dùng chung cho toàn bộ microservices trong hệ thống bf-backend-core.
 */
public final class TenantContextHolder {

    private static final ThreadLocal<UUID> CURRENT_TENANT = new ThreadLocal<>();
    private static final ThreadLocal<UUID> CURRENT_BRANCH = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> SYSTEM_SCOPE =
            ThreadLocal.withInitial(() -> false);

    private TenantContextHolder() {}

    // ─── Tenant ID ────────────────────────────────────────────────────────────

    /**
     * Gán tenantId cho thread hiện tại.
     */
    public static void setTenantId(UUID tenantId) {
        CURRENT_TENANT.set(tenantId);
    }

    /**
     * Trả về tenantId của thread hiện tại, hoặc {@code null} nếu chưa được thiết lập.
     */
    public static UUID getTenantId() {
        return CURRENT_TENANT.get();
    }

    /**
     * Trả về {@code true} nếu thread hiện tại đang có tenantId.
     */
    public static boolean hasTenantId() {
        return CURRENT_TENANT.get() != null;
    }

    /**
     * Trả về tenantId hoặc ném {@link IllegalStateException} nếu context chưa được thiết lập.
     * Dùng trong các operation bắt buộc phải có tenant context.
     */
    public static UUID requireTenantId() {
        UUID tenantId = CURRENT_TENANT.get();
        if (tenantId == null) {
            throw new IllegalStateException(
                    "Tenant context is missing for tenant-scoped operation");
        }
        return tenantId;
    }

    // ─── Branch ID ────────────────────────────────────────────────────────────

    /**
     * Gán branchId cho thread hiện tại.
     */
    public static void setBranchId(UUID branchId) {
        CURRENT_BRANCH.set(branchId);
    }

    /**
     * Trả về branchId của thread hiện tại, hoặc {@code null} nếu chưa được thiết lập.
     */
    public static UUID getBranchId() {
        return CURRENT_BRANCH.get();
    }

    /**
     * Trả về {@code true} nếu thread hiện tại đang có branchId.
     */
    public static boolean hasBranchId() {
        return CURRENT_BRANCH.get() != null;
    }

    /**
     * Trả về branchId hoặc ném {@link IllegalStateException} nếu context chưa được thiết lập.
     * Dùng trong các operation bắt buộc phải có branch context.
     */
    public static UUID requireBranchId() {
        UUID branchId = CURRENT_BRANCH.get();
        if (branchId == null) {
            throw new IllegalStateException(
                    "Branch context is missing for branch-scoped operation");
        }
        return branchId;
    }

    // ─── System Scope ─────────────────────────────────────────────────────────

    /**
     * Bật / tắt System Scope. Khi {@code true}, các Hibernate Filter tenant sẽ bị bypass.
     */
    public static void setSystemScope(boolean systemScope) {
        SYSTEM_SCOPE.set(systemScope);
    }

    /**
     * Trả về {@code true} nếu thread đang chạy ở System Scope (cross-tenant).
     */
    public static boolean isSystemScope() {
        return Boolean.TRUE.equals(SYSTEM_SCOPE.get());
    }

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    /**
     * Xoá toàn bộ context của thread hiện tại.
     * Phải được gọi trong khối {@code finally} sau mỗi request để tránh rò rỉ context.
     */
    public static void clear() {
        CURRENT_TENANT.remove();
        CURRENT_BRANCH.remove();
        SYSTEM_SCOPE.remove();
    }

    // ─── Scoped Execution ─────────────────────────────────────────────────────

    /**
     * Thực thi {@code action} trong System Scope (bypass tenant filter).
     * Đảm bảo khôi phục scope ban đầu kể cả khi action ném exception.
     */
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

    /**
     * Thực thi {@code action} trong System Scope (void variant).
     */
    public static void runAsSystem(Runnable action) {
        Objects.requireNonNull(action, "Action must not be null");
        executeAsSystem(() -> {
            action.run();
            return null;
        });
    }

    /**
     * Thực thi {@code action} với tenantId được chỉ định, sau đó khôi phục tenant ban đầu.
     */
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

    /**
     * Thực thi {@code action} với tenantId được chỉ định (void variant).
     */
    public static void runForTenant(UUID tenantId, Runnable action) {
        Objects.requireNonNull(action, "Action must not be null");
        executeForTenant(tenantId, () -> {
            action.run();
            return null;
        });
    }

    /**
     * Thực thi {@code action} với branchId được chỉ định, sau đó khôi phục branch ban đầu.
     */
    public static <T> T executeForBranch(UUID branchId, Supplier<T> action) {
        Objects.requireNonNull(action, "Action must not be null");
        UUID prevBranch = getBranchId();
        try {
            setBranchId(branchId);
            return action.get();
        } finally {
            if (prevBranch != null) {
                setBranchId(prevBranch);
            } else {
                CURRENT_BRANCH.remove();
            }
        }
    }
}
