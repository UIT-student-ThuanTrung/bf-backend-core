package com.bf.table.dto.request;

import com.bf.table.entity.enums.TableStatus;
import jakarta.validation.constraints.NotNull;

public record TableStatusUpdateRequest(
        @NotNull(message = "Table status must not be null")
        TableStatus status
) {
}
