package com.bf.order.context;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.order.security.OrderScope;
import com.bf.order.security.TenantBranchScope;
import org.slf4j.MDC;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Objects;
import java.util.function.Supplier;

public final class OrderScopeContext {
    private static final ThreadLocal<OrderScope> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<TenantBranchScope> CURRENT_TENANT_BRANCH = new ThreadLocal<>();

    private OrderScopeContext() {}

    public static OrderScope require() {
        OrderScope scope = CURRENT.get();
        if (scope == null) throw new IllegalStateException("Authenticated Order scope required");
        return scope;
    }

    public static OrderScope current() { return CURRENT.get(); }

    public static TenantBranchScope requireTenantBranch() {
        TenantBranchScope scope = CURRENT_TENANT_BRANCH.get();
        if (scope != null) return scope;
        OrderScope userScope = CURRENT.get();
        if (userScope != null) return userScope.tenantBranch();
        throw new IllegalStateException("Authenticated Order scope required");
    }

    public static TenantBranchScope currentTenantBranch() {
        TenantBranchScope scope = CURRENT_TENANT_BRANCH.get();
        if (scope != null) return scope;
        OrderScope userScope = CURRENT.get();
        return userScope != null ? userScope.tenantBranch() : null;
    }

    public static void clear() {
        CURRENT.remove();
        CURRENT_TENANT_BRANCH.remove();
        TenantContextHolder.clear();
        MDC.remove("tenantId");
        MDC.remove("branchId");
        MDC.remove("userId");
    }

    /** Lexical restoration for trusted jobs; never inherits identity into a worker thread implicitly. */
    public static <T> T call(OrderScope scope, Supplier<T> action) {
        Objects.requireNonNull(scope);
        Objects.requireNonNull(action);
        OrderScope previous = CURRENT.get();
        TenantBranchScope previousTenantBranch = CURRENT_TENANT_BRANCH.get();
        TenantBranchScope nextTenantBranch = scope.tenantBranch();
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && !nextTenantBranch.sameBranch(previousTenantBranch)) {
            throw new IllegalStateException("Cannot change Order scope inside a transaction");
        }
        var previousTenant = TenantContextHolder.getTenantId();
        var previousBranch = TenantContextHolder.getBranchId();
        boolean previousSystem = TenantContextHolder.isSystemScope();
        var previousMdc = MDC.getCopyOfContextMap();
        var previousSecurity = SecurityContextHolder.getContext();
        try {
            CURRENT.set(scope);
            CURRENT_TENANT_BRANCH.set(nextTenantBranch);
            TenantContextHolder.clear();
            TenantContextHolder.setTenantId(scope.tenantId());
            TenantContextHolder.setBranchId(scope.branchId());
            MDC.put("tenantId", scope.tenantId().toString());
            MDC.put("branchId", scope.branchId().toString());
            MDC.put("userId", scope.userId().toString());
            // A background job must not inherit a request's Spring Security identity.
            SecurityContextHolder.clearContext();
            return action.get();
        } finally {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
            if (previousTenantBranch == null) CURRENT_TENANT_BRANCH.remove(); else CURRENT_TENANT_BRANCH.set(previousTenantBranch);
            TenantContextHolder.clear();
            if (previousTenant != null) TenantContextHolder.setTenantId(previousTenant);
            if (previousBranch != null) TenantContextHolder.setBranchId(previousBranch);
            TenantContextHolder.setSystemScope(previousSystem);
            if (previousMdc == null) MDC.clear(); else MDC.setContextMap(previousMdc);
            SecurityContextHolder.setContext(previousSecurity);
        }
    }

    /** Lexical tenant/branch scope for authenticated internal service-to-service calls without a user principal. */
    public static <T> T callInternal(TenantBranchScope scope, Supplier<T> action) {
        Objects.requireNonNull(scope);
        Objects.requireNonNull(action);
        OrderScope previous = CURRENT.get();
        TenantBranchScope previousTenantBranch = CURRENT_TENANT_BRANCH.get();
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && !scope.sameBranch(previousTenantBranch)) {
            throw new IllegalStateException("Cannot change Order scope inside a transaction");
        }
        var previousTenant = TenantContextHolder.getTenantId();
        var previousBranch = TenantContextHolder.getBranchId();
        boolean previousSystem = TenantContextHolder.isSystemScope();
        var previousMdc = MDC.getCopyOfContextMap();
        var previousSecurity = SecurityContextHolder.getContext();
        try {
            CURRENT.remove();
            CURRENT_TENANT_BRANCH.set(scope);
            TenantContextHolder.clear();
            TenantContextHolder.setTenantId(scope.tenantId());
            TenantContextHolder.setBranchId(scope.branchId());
            MDC.put("tenantId", scope.tenantId().toString());
            MDC.put("branchId", scope.branchId().toString());
            MDC.remove("userId");
            SecurityContextHolder.clearContext();
            return action.get();
        } finally {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
            if (previousTenantBranch == null) CURRENT_TENANT_BRANCH.remove(); else CURRENT_TENANT_BRANCH.set(previousTenantBranch);
            TenantContextHolder.clear();
            if (previousTenant != null) TenantContextHolder.setTenantId(previousTenant);
            if (previousBranch != null) TenantContextHolder.setBranchId(previousBranch);
            TenantContextHolder.setSystemScope(previousSystem);
            if (previousMdc == null) MDC.clear(); else MDC.setContextMap(previousMdc);
            SecurityContextHolder.setContext(previousSecurity);
        }
    }
}
