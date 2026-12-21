package com.bf.kitchen.dto.response;

import java.time.Instant;
import java.util.UUID;

public record PrepAreaResponse(
        UUID id,
        UUID tenantId,
        UUID branchId,
        String areaCode,
        String areaName,
        String printerName,
        String printerIp,
        Integer printerPort,
        UUID kdsDeviceId,
        Boolean isDefault,
        Boolean isActive,
        Integer sortOrder,
        Long mappingCount,
        Instant createdAt,
        Instant updatedAt,
        UUID printerId,
        String serviceMode
) {
}
