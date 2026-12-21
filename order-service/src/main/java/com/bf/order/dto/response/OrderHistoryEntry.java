package com.bf.order.dto.response;

import com.bf.order.domain.Order.Status;
import com.bf.order.domain.Order.Type;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderHistoryEntry(
        UUID orderId,
        Status status,
        Type orderType,
        String queueNo,
        Instant createdAt,
        BigDecimal paidTotal) {
}
