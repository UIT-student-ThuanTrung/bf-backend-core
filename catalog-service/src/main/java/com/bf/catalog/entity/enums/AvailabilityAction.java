package com.bf.catalog.entity.enums;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Hành động thay đổi trạng thái khả dụng món ăn")
public enum AvailabilityAction {
    @Schema(description = "Báo tạm ngưng phục vụ")
    MARK_UNAVAILABLE,

    @Schema(description = "Mở lại phục vụ thủ công")
    RESUME_MANUAL,

    @Schema(description = "Tự động mở lại khi sang ngày mới theo lịch hẹn")
    RESUME_AUTO_SCHEDULE,

    @Schema(description = "Tự động mở lại khi vào ca mới")
    RESUME_NEW_SHIFT
}
