package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.UserStatus;

import java.time.Instant;
import java.util.UUID;

public record StaffLoginResponse(
    UUID userId,
    UUID tenantId,
    String username,
    String fullName,
    String roleCode,
    UserStatus status,
    Instant authenticatedAt,
    String accessToken,
    String tokenType,
    Long expiresIn
) {}
