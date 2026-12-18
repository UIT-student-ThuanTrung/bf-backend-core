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
        UUID branchId,
        boolean pinLocked,
        Instant pinLockedUntil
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
        this(userId, tenantId, username, fullName, roleCode, status, createdAt, null, false, null);
    }

    public StaffResponse(
            UUID userId,
            UUID tenantId,
            String username,
            String fullName,
            String roleCode,
            UserStatus status,
            Instant createdAt,
            UUID branchId
    ) {
        this(
                userId,
                tenantId,
                username,
                fullName,
                roleCode,
                status,
                createdAt,
                branchId,
                false,
                null);
    }

    public StaffResponse applyPinLock(Instant lockedUntil) {
        return new StaffResponse(
                userId,
                tenantId,
                username,
                fullName,
                roleCode,
                status,
                createdAt,
                branchId,
                lockedUntil != null,
                lockedUntil);
    }
}
