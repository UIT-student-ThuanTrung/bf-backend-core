package com.bf.catalog.dto.request;

import com.bf.catalog.entity.enums.ProductStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(description = "Cập nhật nhanh trạng thái món ăn")
public record ProductStatusUpdateRequest(
    @Schema(description = "Trạng thái mới của món", example = "OUT_OF_STOCK")
    @NotNull(message = "Status is required")
    ProductStatus status
) {}
