package com.bf.catalog.entity.enums;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Lý do tạm ngưng phục vụ món ăn")
public enum UnavailableReason {
    @Schema(description = "Hết nguyên liệu pha chế / chế biến")
    OUT_OF_STOCK,

    @Schema(description = "Sự cố hoặc hỏng hóc máy móc, thiết bị pha chế")
    EQUIPMENT,

    @Schema(description = "Khu vực Bếp / Bar quá tải đơn hàng")
    OVERLOAD,

    @Schema(description = "Lý do khác")
    OTHER
}
