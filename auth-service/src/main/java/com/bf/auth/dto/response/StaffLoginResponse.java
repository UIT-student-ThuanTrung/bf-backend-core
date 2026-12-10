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
        Long expiresIn,
        String refreshToken,
        Instant refreshExpiresAt) {
    public StaffLoginResponse(
            UUID userId,
            UUID tenantId,
            String username,
            String fullName,
            String roleCode,
            UserStatus status,
            Instant authenticatedAt,
            String accessToken,
            String tokenType,
            Long expiresIn) {
        this(
                userId,
                tenantId,
                username,
                fullName,
                roleCode,
                status,
                authenticatedAt,
                accessToken,
                tokenType,
                expiresIn,
                null,
                null);
    }

    public StaffLoginResponse withRefresh(String refresh, Instant expiry) {
        return new StaffLoginResponse(
                userId,
                tenantId,
                username,
                fullName,
                roleCode,
                status,
                authenticatedAt,
                accessToken,
                tokenType,
                expiresIn,
                refresh,
                expiry);
    }
}
