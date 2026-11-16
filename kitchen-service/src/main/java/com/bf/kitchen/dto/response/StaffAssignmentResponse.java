package com.bf.kitchen.dto.response;

import java.time.Instant;
import java.util.UUID;

public record StaffAssignmentResponse(
        UUID id,
        UUID tenantId,
        UUID branchId,
        UUID userId,
        UUID prepAreaId,
        String prepAreaCode,
        String prepAreaName,
        Instant createdAt
) {
}
