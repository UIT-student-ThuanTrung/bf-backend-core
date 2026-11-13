package com.bf.table.dto.response;

import java.util.List;
import java.util.UUID;

public record TableOverviewResponse(
        UUID tenantId,
        UUID branchId,
        Long totalTables,
        Long availableCount,
        Long occupiedCount,
        Long billingCount,
        Long reservedCount,
        List<AreaResponse> areas
) {
}
