package com.bf.order.internal.dto;

import java.util.List;
import java.util.UUID;

public record DraftOrdersCheckResponse(
        UUID productId,
        UUID branchId,
        int totalDraftOrders,
        int totalDraftQuantity,
        List<DraftOrderSummary> draftOrders
) {}
