package com.bf.auth.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Thông tin bản ghi lịch sử phiên truy cập hỗ trợ")
public record TenantSupportAccessLogResponse(
        UUID id,
        UUID tenantId,
        UUID adminId,
        String adminUsername,
        String ticketNumber,
        String reason,
        String consentBasis,
        Instant expiresAt,
        Instant revokedAt,
        Instant createdAt,
        boolean isActive
) {}
