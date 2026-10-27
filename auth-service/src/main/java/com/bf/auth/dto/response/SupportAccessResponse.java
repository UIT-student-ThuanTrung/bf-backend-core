package com.bf.auth.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Thông tin phiên truy cập hỗ trợ và Token ủy quyền tạm thời")
public record SupportAccessResponse(
        @Schema(description = "Mã phiên hỗ trợ duy nhất")
        UUID sessionId,

        @Schema(description = "ID gian hàng mục tiêu")
        UUID tenantId,

        @Schema(description = "Mã gian hàng mục tiêu")
        String tenantCode,

        @Schema(description = "Mã ticket hỗ trợ")
        String ticketNumber,

        @Schema(description = "Lý do truy cập")
        String reason,

        @Schema(description = "Căn cứ điều khoản dịch vụ")
        String consentBasis,

        @Schema(description = "Thời điểm hết hạn của phiên hỗ trợ")
        Instant expiresAt,

        @Schema(description = "JWT Token mang ngữ cảnh tenant mục tiêu để thực hiện thao tác hỗ trợ")
        String accessToken,

        @Schema(description = "Loại Token", example = "Bearer")
        String tokenType,

        @Schema(description = "Thời hạn hiệu lực tính bằng giây")
        long expiresInSeconds
) {}
