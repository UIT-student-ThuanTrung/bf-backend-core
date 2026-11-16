package com.bf.table.dto.event;

import java.time.Instant;
import java.util.UUID;

public record TableLockEvent(
        String eventType,
        UUID tenantId,
        UUID branchId,
        UUID tableId,
        String lockedBy,
        Instant timestamp
) {
    public static TableLockEvent of(UUID tenantId, UUID branchId, UUID tableId, String lockedBy) {
        return new TableLockEvent("TABLE_LOCKED", tenantId, branchId, tableId, lockedBy, Instant.now());
    }
}
