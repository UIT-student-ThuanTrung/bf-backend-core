package com.bf.order.context;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.order.security.OrderScope;
import org.slf4j.MDC;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Objects;
import java.util.function.Supplier;

public final class OrderScopeContext {
    private static final ThreadLocal<OrderScope> CURRENT = new ThreadLocal<>();

    private OrderScopeContext() {}

    public static OrderScope require() {
        OrderScope scope = CURRENT.get();
        if (scope == null) throw new IllegalStateException("Authenticated Order scope required");
        return scope;
    }

    public static OrderScope current() { return CURRENT.get(); }

    public static void clear() {
        CURRENT.remove();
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
        if (TransactionSynchronizationManager.isActualTransactionActive() && !scope.sameBranch(previous)) {
            throw new IllegalStateException("Cannot change Order scope inside a transaction");
        }
        var previousTenant = TenantContextHolder.getTenantId();
        var previousBranch = TenantContextHolder.getBranchId();
        boolean previousSystem = TenantContextHolder.isSystemScope();
        var previousMdc = MDC.getCopyOfContextMap();
        var previousSecurity = SecurityContextHolder.getContext();
        try {
            CURRENT.set(scope);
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
            TenantContextHolder.clear();
            if (previousTenant != null) TenantContextHolder.setTenantId(previousTenant);
            if (previousBranch != null) TenantContextHolder.setBranchId(previousBranch);
            TenantContextHolder.setSystemScope(previousSystem);
            if (previousMdc == null) MDC.clear(); else MDC.setContextMap(previousMdc);
            SecurityContextHolder.setContext(previousSecurity);
        }
    }
}
