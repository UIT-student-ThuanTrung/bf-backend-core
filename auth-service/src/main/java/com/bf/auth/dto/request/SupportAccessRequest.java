package com.bf.auth.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

@Schema(description = "Yêu cầu cấp quyền truy cập hỗ trợ kỹ thuật vào dữ liệu gian hàng (Delegated Support Access)")
public record SupportAccessRequest(
        @NotBlank(message = "Ticket number is required")
        @Schema(description = "Mã ticket hoặc phiếu yêu cầu hỗ trợ", example = "TICKET-2026-9981")
        String ticketNumber,

        @NotBlank(message = "Reason for support access is required")
        @Schema(description = "Lý do truy cập dữ liệu gian hàng", example = "Khách hàng yêu cầu hỗ trợ kiểm tra lỗi đồng bộ đơn hàng")
        String reason,

        @Min(value = 15, message = "Duration must be at least 15 minutes")
        @Max(value = 120, message = "Duration must not exceed 120 minutes")
        @Schema(description = "Thời hạn truy cập (phút), từ 15 đến 120 phút. Mặc định 30 phút nếu để trống.", example = "30")
        Integer durationMinutes,

        @Schema(description = "Căn cứ điều khoản dịch vụ (ToS) được chủ quán chấp thuận", example = "TERMS_OF_SERVICE_SECTION_8_2")
        String consentBasis,

        @NotNull(message = "Terms of Service consent verification is mandatory")
        @Schema(description = "Xác nhận chủ quán đã chấp thuận qua Điều khoản Dịch vụ", example = "true")
        Boolean consentVerified
) {}
