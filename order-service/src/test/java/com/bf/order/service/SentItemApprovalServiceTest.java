package com.bf.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.SentItemChange;
import com.bf.order.integration.ItemPinClient;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.OrderRepository;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.security.OrderScope;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

class SentItemApprovalServiceTest {
    @Test
    void noteAndPartStateAreBoundAndWrongCounterOrWaiterIsDenied() {
        var tenant = UUID.randomUUID();
        var branch = UUID.randomUUID();
        var device = UUID.randomUUID();
        var shift = UUID.randomUUID();
        var line = UUID.randomUUID();
        var id = UUID.randomUUID();
        var item = mock(Order.Item.class);
        when(item.orderItemId()).thenReturn(line);
        when(item.quantity()).thenReturn(2);
        when(item.status()).thenReturn(Order.Progress.QUEUED);
        var part = mock(Order.Part.class);
        when(part.orderItemId()).thenReturn(line);
        when(part.partId()).thenReturn(id);
        var batch = mock(Order.Batch.class);
        when(batch.parts()).thenReturn(List.of(part));
        var order = mock(Order.class);
        when(order.orderId()).thenReturn(UUID.randomUUID());
        when(order.tenantId()).thenReturn(tenant);
        when(order.branchId()).thenReturn(branch);
        when(order.shiftId()).thenReturn(shift);
        when(order.status()).thenReturn(Order.Status.PENDING);
        when(order.items()).thenReturn(List.of(item));
        when(order.batches()).thenReturn(List.of(batch));
        var repository = mock(OrderRepository.class);
        var json = JsonMapper.builder().build();
        when(repository.encode(any())).thenAnswer(call -> json.writeValueAsString(call.getArgument(0)));
        var dependencies = mock(OrderDependencies.class);
        when(dependencies.verifyShift(shift))
                .thenReturn(new Order.OpenShift(shift, tenant, branch, "OPEN", device, "ACTIVE"));
        when(dependencies.currentPos()).thenReturn(device);
        var service =
                new SentItemApprovalService(
                        repository, dependencies, mock(OrderTransactionExecutor.class), mock(ItemPinClient.class));
        var stored = new OrderRepository.Stored(order, 2, 0);
        var before = new SentItemApprovalService.Change(
                line, SentItemChange.Operation.NOTE, SentItemChange.Reason.INPUT_ERROR, "A", 2, List.of());
        var after = new SentItemApprovalService.Change(
                line, SentItemChange.Operation.NOTE, SentItemChange.Reason.INPUT_ERROR, "B", 2, List.of());
        var facts = List.of(new SentItemChange.Fact(id, SentItemChange.State.QUEUED));
        when(dependencies.preparation(line)).thenReturn(facts);
        var cashier = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.CASHIER);
        var waiter = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.WAITER);
        assertThatThrownBy(() -> OrderScopeContext.call(waiter, () -> service.assess(stored, before, null)))
                .hasMessage("ITEM_CHANGE_FORBIDDEN");
        OrderScopeContext.call(
                cashier,
                () -> {
                    var first = service.assess(stored, before, null);
                    var second = service.assess(stored, after, null);
                    assertThat(first.binding().fingerprint()).isNotEqualTo(second.binding().fingerprint());
                    var done = List.of(new SentItemChange.Fact(id, SentItemChange.State.DONE));
                    when(dependencies.preparation(line)).thenReturn(done);
                    assertThatThrownBy(() -> service.assess(stored, before, null))
                            .hasMessage("ITEM_QUOTE_REQUIRED");
                    when(dependencies.preparation(line)).thenReturn(facts);
                    when(dependencies.currentPos()).thenReturn(UUID.randomUUID());
                    assertThatThrownBy(() -> service.assess(stored, before, null))
                            .hasMessage("ORIGINAL_POS_REQUIRED");
                    return null;
                });
    }
}
