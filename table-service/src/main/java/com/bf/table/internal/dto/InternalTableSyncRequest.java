package com.bf.table.internal.dto;

import com.bf.table.entity.enums.TableStatus;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record InternalTableSyncRequest(
        @NotNull(message = "Trạng thái bàn không được để trống")
        TableStatus status,

        UUID orderId,

        String orderCode,

        BigDecimal currentAmount,

        Instant occupiedAt
) {
}
