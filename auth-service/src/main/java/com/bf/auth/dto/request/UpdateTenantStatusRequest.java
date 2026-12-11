package com.bf.auth.dto.request;

import com.bf.auth.entity.enums.TenantStatus;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

@Schema(description = "Yêu cầu thay đổi trạng thái gian hàng (Khóa / Mở khóa)")
public record UpdateTenantStatusRequest(
        @NotNull(message = "Target status is required")
                @Schema(
                        description = "Trạng thái mới của gian hàng (ACTIVE, SUSPENDED, INACTIVE)",
                        example = "SUSPENDED")
                TenantStatus status,
        @Schema(
                        description = "Lý do thay đổi trạng thái gian hàng",
                        example = "Vi phạm chính sách thanh toán dịch vụ SaaS")
                String reason,
        @Pattern(regexp = "[A-Za-z0-9_-]{43}", message = "Invalid tenant lock proof")
                @Schema(
                        description =
                                "Single-use proof from prepare-lock, required for ACTIVE to"
                                        + " SUSPENDED/INACTIVE. Expires after five minutes.")
                String lockProof) {
    public UpdateTenantStatusRequest(TenantStatus status, String reason) {
        this(status, reason, null);
    }
}
