package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.UserStatus;

import java.time.Instant;
import java.util.UUID;

public record StaffResponse(
    UUID userId,
    UUID tenantId,
    String username,
    String fullName,
    String roleCode,
    UserStatus status,
    Instant createdAt,
    UUID branchId
) {

    public StaffResponse(
            UUID userId,
            UUID tenantId,
            String username,
            String fullName,
            String roleCode,
            UserStatus status,
            Instant createdAt
    ) {
        this(userId, tenantId, username, fullName, roleCode, status, createdAt, null);
    }
}
