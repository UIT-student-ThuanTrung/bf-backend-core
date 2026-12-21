package com.bf.table.dto.request;

import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TableEventRequest(
        UUID eventId,
        UUID tableId,
        UUID orderId,
        long claimEpoch,
        int orderVersion,
        String status,
        Instant occurredAt,
        @PositiveOrZero BigDecimal currentAmount
) {
    public TableEventRequest(UUID eventId, UUID tableId, UUID orderId, long claimEpoch,
                             int orderVersion, String status, Instant occurredAt) {
        this(eventId, tableId, orderId, claimEpoch, orderVersion, status, occurredAt, null);
    }
}
