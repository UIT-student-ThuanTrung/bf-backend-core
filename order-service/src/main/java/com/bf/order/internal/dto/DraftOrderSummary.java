package com.bf.order.internal.dto;

import java.util.UUID;

public record DraftOrderSummary(
        UUID orderId,
        UUID tableId,
        String tableLabel,
        UUID orderItemId,
        UUID variantId,
        int quantity,
        UUID createdBy
) {}
