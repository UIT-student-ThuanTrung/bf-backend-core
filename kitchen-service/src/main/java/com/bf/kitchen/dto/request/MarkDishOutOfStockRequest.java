package com.bf.kitchen.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

import java.time.Instant;

@Schema(description = "Yêu cầu báo tạm hết món / ngưng phục vụ từ màn hình KDS (US-12)")
public record MarkDishOutOfStockRequest(
        @Schema(description = "Mã lý do ngưng phục vụ (OUT_OF_STOCK, EQUIPMENT, OVERLOAD, OTHER)", example = "OUT_OF_STOCK")
        String reason,

        @Size(max = 255, message = "Chi tiết lý do không vượt quá 255 ký tự")
        @Schema(description = "Chi tiết lý do (ví dụ: Hết trứng gà tươi)", example = "Hết trứng gà tươi")
        String reasonDetail,

        @Schema(description = "Tự động mở lại khi sang ngày mới / ca mới (mặc định true)", example = "true")
        Boolean autoResumeOnNewDay,

        @Schema(description = "Thời điểm hẹn giờ tự động mở lại tùy chỉnh (nếu có)")
        Instant customResumeTime
) {}
