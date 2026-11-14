package com.bf.table.dto.response;

import java.util.List;
import java.util.UUID;

public record AreaResponse(
        UUID id,
        UUID tenantId,
        UUID branchId,
        String areaCode,
        String areaName,
        Integer sortOrder,
        Long availableCount,
        Long totalCount,
        List<DiningTableResponse> tables
) {
}
