package com.bf.catalog.dto.response;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record PosOptionsResponse(UUID tenantId, UUID branchId, UUID productId,
        boolean available, String unavailableReason, List<PosOptionGroup> groups) {
    public record PosOptionGroup(UUID id, String name, boolean required, int minSelect,
            int maxSelect, List<PosOptionItem> items) {}

    public record PosOptionItem(UUID id, String name, BigDecimal priceDelta, boolean topping) {}
}
