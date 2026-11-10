package com.bf.auth.dto.request;

import com.bf.auth.entity.enums.SubscriptionPlan;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;

@Schema(description = "Yêu cầu thay đổi gói cước dịch vụ của gian hàng")
public record ChangePlanRequest(
        @NotNull(message = "Subscription plan is required")
        @Schema(description = "Gói cước mới (FREE_TRIAL, STARTER, GROWTH, ENTERPRISE)", example = "GROWTH")
        SubscriptionPlan plan,

        @Schema(description = "Thời hạn hết hạn của gói cước mới", example = "2027-12-31T23:59:59Z")
        Instant planExpiresAt,

        @NotBlank(message = "Reason for plan change is required")
        @Schema(description = "Lý do thay đổi/nâng cấp gói cước", example = "Khách hàng nâng cấp gói Growth thời hạn 1 năm")
        String reason
) {}
