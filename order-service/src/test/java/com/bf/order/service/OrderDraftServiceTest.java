package com.bf.order.service;

import com.bf.order.internal.dto.DraftOrderSummary;
import com.bf.order.internal.dto.DraftOrdersCheckResponse;
import com.bf.order.persistence.OrderDraftRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderDraftServiceTest {

    @Mock
    private OrderDraftRepository draftRepository;

    @InjectMocks
    private OrderDraftService orderDraftService;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();

    @Test
    @DisplayName("Should correctly calculate unique orders count and total quantity")
    void checkDraftItems_withMultipleOrders_shouldCalculateAggregates() {
        UUID order1 = UUID.randomUUID();
        UUID order2 = UUID.randomUUID();

        DraftOrderSummary item1 = new DraftOrderSummary(
                order1, UUID.randomUUID(), "Bàn 01", UUID.randomUUID(), UUID.randomUUID(), 2, UUID.randomUUID());
        DraftOrderSummary item2 = new DraftOrderSummary(
                order1, UUID.randomUUID(), "Bàn 01", UUID.randomUUID(), UUID.randomUUID(), 3, UUID.randomUUID());
        DraftOrderSummary item3 = new DraftOrderSummary(
                order2, null, "Mang đi", UUID.randomUUID(), UUID.randomUUID(), 1, UUID.randomUUID());

        when(draftRepository.findDraftOrdersByProductOrVariant(tenantId, branchId, productId, null))
                .thenReturn(List.of(item1, item2, item3));

        DraftOrdersCheckResponse response = orderDraftService.checkDraftItems(tenantId, branchId, productId, null);

        assertThat(response).isNotNull();
        assertThat(response.productId()).isEqualTo(productId);
        assertThat(response.branchId()).isEqualTo(branchId);
        assertThat(response.totalDraftOrders()).isEqualTo(2); // order1 and order2 distinct
        assertThat(response.totalDraftQuantity()).isEqualTo(6); // 2 + 3 + 1
        assertThat(response.draftOrders()).hasSize(3);

        verify(draftRepository, times(1)).findDraftOrdersByProductOrVariant(tenantId, branchId, productId, null);
    }

    @Test
    @DisplayName("Should return zero counts when no draft items found")
    void checkDraftItems_noDraftOrders_shouldReturnZeros() {
        when(draftRepository.findDraftOrdersByProductOrVariant(tenantId, branchId, productId, null))
                .thenReturn(Collections.emptyList());

        DraftOrdersCheckResponse response = orderDraftService.checkDraftItems(tenantId, branchId, productId, null);

        assertThat(response).isNotNull();
        assertThat(response.totalDraftOrders()).isZero();
        assertThat(response.totalDraftQuantity()).isZero();
        assertThat(response.draftOrders()).isEmpty();
    }
}
