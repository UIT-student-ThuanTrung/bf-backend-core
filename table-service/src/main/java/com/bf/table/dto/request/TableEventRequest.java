package com.bf.table.dto.request;

import java.time.Instant;
import java.util.UUID;

public record TableEventRequest(
        UUID eventId,
        UUID tableId,
        UUID orderId,
        long claimEpoch,
        int orderVersion,
        String status,
        Instant occurredAt
) {}
