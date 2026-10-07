package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;

import java.time.Instant;
import java.util.UUID;

public record CreateStoreResponse(
    UUID tenantId,
    String tenantCode,
    String storeName,
    TenantStatus tenantStatus,
    UUID ownerId,
    String username,
    String email,
    String fullName,
    String roleCode,
    UserStatus userStatus,
    Instant createdAt,
    String message
) {}
