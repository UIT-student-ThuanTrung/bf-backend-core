package com.bf.order.service;

import com.bf.order.api.GuestTableApi.GuestDish;
import com.bf.order.api.GuestTableApi.GuestLine;
import com.bf.order.api.GuestTableApi.GuestMenu;
import com.bf.order.api.GuestTableApi.GuestRequest;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.security.OrderScope;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GuestTableServiceTest {
    private final UUID shift = randomUUID();
    private final UUID table = randomUUID();
    private final UUID item = randomUUID();
    private final UUID device = randomUUID();
    private final OrderScope scope = new OrderScope(randomUUID(), randomUUID(), randomUUID(), OrderScope.Role.CASHIER);
    private final OrderDependencies dependencies = mock(OrderDependencies.class);
    private final OrderService orders = mock(OrderService.class);
    private final GuestTableService service = new GuestTableService(orders, dependencies, mock(VietQrPaymentService.class));

    @Test
    void restrictsTableDeviceAndCounterAndRequiresAuthenticatedAcceptance() {
        when(dependencies.currentPos()).thenReturn(device);
        when(dependencies.verifyShift(shift)).thenReturn(new Order.OpenShift(shift, scope.tenantId(),
                scope.branchId(), "OPEN", device, "ACTIVE"));
        when(dependencies.transferTableName(table, true)).thenReturn("A1");
        var menu = new GuestMenu(table, shift, List.of(new GuestDish(item, "Latte", 35000, List.of())));
        var invite = OrderScopeContext.call(scope, () -> service.open(menu));
        var other = new OrderScope(randomUUID(), scope.branchId(), scope.userId(), scope.role());
        assertEquals(404, assertThrows(OrderFailure.class, () -> OrderScopeContext.call(other,
                () -> service.accept(invite.orderId()))).status());
        var token = invite.invite();
        var guest = randomUUID();
        var read = new GuestRequest(token, guest, null, false);
        assertEquals("A1", service.visit(read).table());
        assertEquals(403, assertThrows(OrderFailure.class,
                () -> service.visit(new GuestRequest(token, randomUUID(), null, false))).status());
        assertEquals(400, assertThrows(OrderFailure.class, () -> service.visit(new GuestRequest(token,
                guest, List.of(new GuestLine(randomUUID(), 1, List.of())), false))).status());
        var send = new GuestRequest(token, guest, List.of(new GuestLine(item, 1, List.of())), false);
        assertEquals("WAITING", service.visit(send).state());
        assertEquals("WAITING", service.visit(send).state());
        for (int i = 4; i < 30; i++) {
            service.visit(read);
        }
        assertEquals(429, assertThrows(OrderFailure.class, () -> service.visit(read)).status());
        verifyNoInteractions(orders);
    }
}
