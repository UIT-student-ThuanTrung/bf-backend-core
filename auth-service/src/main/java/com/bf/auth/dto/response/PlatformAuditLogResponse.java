package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.AuditAction;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Schema(description = "Thông tin chi tiết bản ghi nhật ký kiểm toán nền tảng (Platform Audit Log)")
public record PlatformAuditLogResponse(
        @Schema(description = "Mã nhật ký định danh duy nhất (UUID)")
        UUID id,

        @Schema(description = "ID của quản trị viên thực hiện")
        UUID adminId,

        @Schema(description = "Username của quản trị viên")
        String adminUsername,

        @Schema(description = "Hành động kiểm toán")
        AuditAction action,

        @Schema(description = "ID gian hàng mục tiêu (nếu có)")
        UUID targetTenantId,

        @Schema(description = "Mã gian hàng mục tiêu (nếu có)")
        String targetTenantCode,

        @Schema(description = "Tên gian hàng mục tiêu (nếu có)")
        String targetTenantName,

        @Schema(description = "Chi tiết tham số hành động dạng key-value JSON")
        Map<String, Object> details,

        @Schema(description = "Lý do thực hiện hành động")
        String reason,

        @Schema(description = "Địa chỉ IP thực hiện")
        String ipAddress,

        @Schema(description = "User-Agent client")
        String userAgent,

        @Schema(description = "Thời điểm ghi nhận nhật ký")
        Instant createdAt
) {}

