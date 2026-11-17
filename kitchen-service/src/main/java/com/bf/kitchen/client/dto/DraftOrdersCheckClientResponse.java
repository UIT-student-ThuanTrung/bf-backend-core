package com.bf.kitchen.client.dto;

import java.util.List;
import java.util.UUID;

public record DraftOrdersCheckClientResponse(
        UUID productId,
        UUID branchId,
        int totalDraftOrders,
        int totalDraftQuantity,
        List<DraftOrderSummaryClientDto> draftOrders
) {
    public record DraftOrderSummaryClientDto(
            UUID orderId,
            UUID tableId,
            String tableLabel,
            UUID orderItemId,
            UUID variantId,
            int quantity,
            UUID createdBy
    ) {}
}
