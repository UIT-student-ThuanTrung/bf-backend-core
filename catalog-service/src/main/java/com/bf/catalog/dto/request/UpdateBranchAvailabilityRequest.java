package com.bf.catalog.dto.request;

import com.bf.catalog.entity.enums.UnavailableReason;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Yêu cầu cập nhật trạng thái khả dụng của món theo chi nhánh")
public record UpdateBranchAvailabilityRequest(
        @Schema(description = "ID chi nhánh (nếu không truyền sẽ lấy từ JWT context)")
        UUID branchId,

        @NotNull(message = "isAvailable is required")
        @Schema(description = "Trạng thái khả dụng: true = đang phục vụ, false = tạm ngưng")
        Boolean isAvailable,

        @Schema(description = "Lý do tạm ngưng (nếu isAvailable = false)")
        UnavailableReason unavailableReason,

        @Size(max = 255, message = "Reason detail cannot exceed 255 characters")
        @Schema(description = "Chi tiết lý do tạm ngưng")
        String reasonDetail,

        @Schema(description = "Thời điểm tự động mở lại phục vụ (null = mở lại thủ công)")
        Instant availableAgainAt,

        @Schema(description = "Tự động mở lại khi sang ngày mới")
        Boolean autoResumeOnNewDay
) {}
