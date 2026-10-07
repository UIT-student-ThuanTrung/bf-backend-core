package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.UserStatus;

import java.time.Instant;
import java.util.UUID;

public record RegisterAccountResponse(
    UUID userId,
    String fullName,
    String phone,
    String email,
    UserStatus status,
    Instant createdAt,
    String message
) {}
