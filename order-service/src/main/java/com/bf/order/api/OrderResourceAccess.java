package com.bf.order.api;

import com.bf.order.context.OrderScopeContext;
import java.util.UUID;
import org.slf4j.LoggerFactory;

public final class OrderResourceAccess {
    private OrderResourceAccess() {}

    /** Called after a scoped lookup; does not query globally to discover whether another tenant owns the ID. */
    public static OrderResourceMissing missing(UUID resourceId) {
        var scope = OrderScopeContext.require();
        LoggerFactory.getLogger(OrderResourceAccess.class).warn(
            "Order scoped resource unavailable tenant={} branch={} actor={} resource={} trace={}",
            scope.tenantId(), scope.branchId(), scope.userId(), resourceId, org.slf4j.MDC.get("requestId"));
        return new OrderResourceMissing();
    }

    public static final class OrderResourceMissing extends RuntimeException {
        private OrderResourceMissing() { super("Resource not found"); }
    }
}
