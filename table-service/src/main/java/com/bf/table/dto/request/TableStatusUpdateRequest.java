package com.bf.table.dto.request;

import com.bf.table.entity.enums.TableStatus;
import jakarta.validation.constraints.NotNull;

public record TableStatusUpdateRequest(
        @NotNull(message = "Trạng thái bàn không được để trống")
        TableStatus status
) {
}
