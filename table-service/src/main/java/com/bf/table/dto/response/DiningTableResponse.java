package com.bf.table.dto.response;

import com.bf.table.entity.enums.TableShape;
import com.bf.table.entity.enums.TableStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record DiningTableResponse(
        UUID id,
        UUID tenantId,
        UUID branchId,
        UUID areaId,
        String areaName,
        String tableCode,
        String tableName,
        Integer capacity,
        Integer posX,
        Integer posY,
        TableShape shape,
        Integer rotation,
        TableStatus status,
        UUID currentOrderId,
        String currentOrderCode,
        BigDecimal currentAmount,
        Instant occupiedAt,
        Long occupiedMinutes,
        Boolean isLocked,
        String lockedBy,
        Integer version
) {
}
