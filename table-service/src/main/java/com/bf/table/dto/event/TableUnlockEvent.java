package com.bf.table.dto.event;

import java.time.Instant;
import java.util.UUID;

public record TableUnlockEvent(
        String eventType,
        UUID tenantId,
        UUID branchId,
        UUID tableId,
        Instant timestamp
) {
    public static TableUnlockEvent of(UUID tenantId, UUID branchId, UUID tableId) {
        return new TableUnlockEvent("TABLE_UNLOCKED", tenantId, branchId, tableId, Instant.now());
    }
}
