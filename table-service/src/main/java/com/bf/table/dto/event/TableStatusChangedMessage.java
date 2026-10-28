package com.bf.table.dto.event;

import com.bf.table.dto.response.DiningTableResponse;

import java.time.Instant;
import java.util.UUID;

public record TableStatusChangedMessage(
        String eventType,
        UUID eventId,
        Instant timestamp,
        UUID tenantId,
        UUID branchId,
        DiningTableResponse data
) {
    public static TableStatusChangedMessage of(UUID tenantId, UUID branchId, DiningTableResponse table) {
        return new TableStatusChangedMessage(
                "TABLE_STATUS_CHANGED",
                UUID.randomUUID(),
                Instant.now(),
                tenantId,
                branchId,
                table
        );
    }
}
