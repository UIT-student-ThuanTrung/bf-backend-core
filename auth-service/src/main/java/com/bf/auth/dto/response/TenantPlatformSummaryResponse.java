package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * DTO phản hồi danh sách tóm tắt gian hàng phục vụ Portal quản trị nền tảng (SUPER_ADMIN).
 * Tuân thủ AC-6: Tuyệt đối không chứa password_hash hay thông tin bí mật của chủ quán/nhân viên.
 */
public record TenantPlatformSummaryResponse(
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
        String ownerEmail
) {}

