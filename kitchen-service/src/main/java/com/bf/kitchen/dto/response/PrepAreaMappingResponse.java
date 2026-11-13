package com.bf.kitchen.dto.response;

import com.bf.kitchen.entity.enums.PrepTargetType;

import java.time.Instant;
import java.util.UUID;

public record PrepAreaMappingResponse(
        UUID id,
        UUID tenantId,
        UUID branchId,
        UUID prepAreaId,
        String prepAreaName,
        PrepTargetType targetType,
        UUID targetId,
        Integer priority,
        Instant createdAt
) {
}
