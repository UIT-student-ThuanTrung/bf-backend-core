package com.bf.order.service;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order.Status;
import com.bf.order.domain.Order.Type;
import com.bf.order.domain.OrderFailure;
import com.bf.order.dto.response.OrderHistoryEntry;
import com.bf.order.repository.OrderHistoryRepository;
import com.bf.order.security.OrderScope;
import com.bf.order.security.OrderScope.Role;
import com.bf.order.service.impl.OrderHistoryService;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OrderHistoryServiceTest {
    private final OrderHistoryRepository repository = mock(OrderHistoryRepository.class);
    private final OrderHistoryService service = new OrderHistoryService(repository);
    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();

    @Test
    void returnsOnlyOnePageOfTheRequestedBranchAndDetectsMoreRows() {
        var manager = scope(Role.MANAGER);
        var rows = IntStream.range(0, 26)
                .mapToObj(index -> new OrderHistoryEntry(
                        UUID.randomUUID(), Status.PAID, Type.DINE_IN, null, Instant.EPOCH, BigDecimal.TEN))
                .toList();
        when(repository.recent(manager.tenantBranch(), 26, 25)).thenReturn(rows);

        var page = OrderScopeContext.call(manager, () -> service.list(1));

        assertThat(page.tenantId()).isEqualTo(tenantId);
        assertThat(page.branchId()).isEqualTo(branchId);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.entries()).containsExactlyElementsOf(rows.subList(0, 25));
        assertThat(page.hasMore()).isTrue();
    }

    @Test
    void rejectsNonManagersAndInvalidPagesBeforeReadingOrders() {
        assertThatThrownBy(() -> OrderScopeContext.call(scope(Role.CASHIER), () -> service.list(0)))
                .isInstanceOf(OrderFailure.class)
                .hasMessage("ORDER_HISTORY_FORBIDDEN");
        assertThatThrownBy(() -> OrderScopeContext.call(scope(Role.OWNER), () -> service.list(-1)))
                .isInstanceOf(OrderFailure.class)
                .hasMessage("INVALID_ORDER_HISTORY_PAGE");
        verifyNoInteractions(repository);
    }

    private OrderScope scope(Role role) {
        return new OrderScope(tenantId, branchId, UUID.randomUUID(), role);
    }
}
