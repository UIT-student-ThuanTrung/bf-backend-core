package com.bf.catalog.entity.enums;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Trạng thái hiển thị của nhóm danh mục món ăn")
public enum CategoryStatus {
    @Schema(description = "Nhóm danh mục đang hiển thị trên POS và Menu")
    ACTIVE,

    @Schema(description = "Tạm ẩn nhóm danh mục khỏi POS")
    INACTIVE
}
