package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.TenantStatus;

import java.time.Instant;
import java.util.UUID;

public record RegisterTenantResponse(
    UUID tenantId,
    String tenantCode,
    String tenantName,
    TenantStatus tenantStatus,
    UUID ownerId,
    String username,
    String email,
    String fullName,
    String roleCode,
    Instant createdAt,
    String message
) {}
