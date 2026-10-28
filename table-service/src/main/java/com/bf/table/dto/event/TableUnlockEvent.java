package com.bf.table.dto.event;

import java.time.Instant;
import java.util.UUID;

public record TableUnlockEvent(
        String eventType,
        UUID tableId,
        Instant timestamp
) {
    public static TableUnlockEvent of(UUID tableId) {
        return new TableUnlockEvent("TABLE_UNLOCKED", tableId, Instant.now());
    }
}
