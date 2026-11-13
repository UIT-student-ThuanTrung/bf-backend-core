package com.bf.kitchen.dto.request;

import com.bf.kitchen.entity.enums.PrepTargetType;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public record AssignMappingRequest(
        @NotNull(message = "Target type must not be null (CATEGORY or PRODUCT)")
        PrepTargetType targetType,

        @NotEmpty(message = "Target IDs list must not be empty")
        List<UUID> targetIds,

        Integer priority
) {
}
