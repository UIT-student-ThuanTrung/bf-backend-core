package com.bf.catalog.entity.enums;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Trạng thái kinh doanh của món ăn")
public enum ProductStatus {
    @Schema(description = "Đang bán bình thường")
    ACTIVE,

    @Schema(description = "Tạm hết món (hết nguyên liệu / KDS báo hết)")
    OUT_OF_STOCK,

    @Schema(description = "Ngưng kinh doanh / Đã xóa mềm")
    INACTIVE
}
