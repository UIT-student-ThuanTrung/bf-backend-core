package com.bf.catalog.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

@Schema(description = "Kết quả kiểm tra khả dụng hàng loạt món")
public record BatchAvailabilityCheckResponse(
        UUID branchId,
        List<UnavailableProductItem> unavailableProducts
) {
    public record UnavailableProductItem(
            UUID productId,
            String productCode,
            String productName,
            String reason,
            String reasonDetail
    ) {}
}
