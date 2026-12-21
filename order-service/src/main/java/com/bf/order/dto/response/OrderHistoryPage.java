package com.bf.order.dto.response;

import java.util.List;
import java.util.UUID;

public record OrderHistoryPage(
        UUID tenantId,
        UUID branchId,
        int page,
        List<OrderHistoryEntry> entries,
        boolean hasMore) {
}
