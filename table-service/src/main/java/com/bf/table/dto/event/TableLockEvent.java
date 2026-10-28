package com.bf.table.dto.event;

import java.time.Instant;
import java.util.UUID;

public record TableLockEvent(
        String eventType,
        UUID tableId,
        String lockedBy,
        Instant timestamp
) {
    public static TableLockEvent of(UUID tableId, String lockedBy) {
        return new TableLockEvent("TABLE_LOCKED", tableId, lockedBy, Instant.now());
    }
}
