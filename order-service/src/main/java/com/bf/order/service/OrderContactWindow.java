package com.bf.order.service;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.OrderRepository;
import com.bf.order.security.OrderScope.Role;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

@Service
public record OrderContactWindow(OrderRepository orders, OrderDependencies dependencies,
        OrderContactAuthorities authorities) {

    public record ContactWindow(int retentionDays, int version) {}

    public ContactWindow window(UUID id) {
        var scope = OrderScopeContext.require();
        if (scope.role() != Role.CASHIER) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
        var stored = orders.get(id);
        if (stored.order().orderType() != Order.Type.TAKEAWAY || stored.order().completed()) {
            throw OrderFailure.conflict("CONTACT_NOT_SUPPORTED");
        }
        authorities.requireBranch();
        var days = dependencies.takeawayPolicy()
                .requireContactRetention(scope.tenantId(), scope.branchId(), Instant.now());
        var shift = dependencies.verifyShift(stored.order().shiftId());
        shift.require(scope.tenantId(), scope.branchId());
        if (!stored.order().shiftId().equals(shift.shiftId()) || shift.deviceId() == null
                || !"ACTIVE".equals(shift.deviceStatus()) || !shift.deviceId().equals(dependencies.currentPos())) {
            throw new OrderFailure(403, "ACTIVE_ORIGINAL_COUNTER_REQUIRED");
        }
        return new ContactWindow(days, stored.version());
    }
}
