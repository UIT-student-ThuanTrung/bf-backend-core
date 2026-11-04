package com.bf.catalog.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.UUID;

@Schema(description = "Thông tin biến thể / kích cỡ của món ăn")
public record ProductVariantResponse(
    @Schema(description = "ID biến thể (UUID)", example = "a1b2c3d4-1111-2222-3333-444455556666")
    UUID id,

    @Schema(description = "Mã kích cỡ", example = "M")
    String sizeCode,

    @Schema(description = "Tên kích cỡ", example = "Size Vừa (M)")
    String sizeName,

    @Schema(description = "Giá cơ sở (VND)", example = "35000.0")
    BigDecimal basePrice,

    @Schema(description = "Thứ tự hiển thị", example = "0")
    int sortOrder,

    @Schema(description = "Trạng thái khả dụng", example = "true")
    boolean isActive
) {}
