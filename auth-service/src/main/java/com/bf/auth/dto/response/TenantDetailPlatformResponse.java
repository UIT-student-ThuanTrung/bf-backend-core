package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

/**
 * Phản hồi chi tiết thông tin gian hàng cho SUPER_ADMIN.
 * Tuân thủ AC-6: Tuyệt đối không để lộ mật khẩu, PIN hay thông tin nhạy cảm của người dùng.
 */
@Schema(description = "Chi tiết thông tin gian hàng trên toàn nền tảng dành cho SUPER_ADMIN")
public record TenantDetailPlatformResponse(
        UUID id,
        String tenantCode,
        String tenantName,
        TenantStatus status,
        SubscriptionPlan subscriptionPlan,
        Instant planExpiresAt,
        String suspensionReason,
        Instant suspendedAt,
        Instant createdAt,
        UUID ownerId,
        String ownerFullName,
        String ownerPhone,
        String ownerEmail,
        String ownerUsername,
        boolean hasActiveSupportSession
) {}
