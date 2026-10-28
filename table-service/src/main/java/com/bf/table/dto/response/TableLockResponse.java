package com.bf.table.dto.response;

import java.util.UUID;

public record TableLockResponse(
        UUID tableId,
        boolean locked,
        String lockedBy,
        long expiresInSeconds,
        String message
) {
}
