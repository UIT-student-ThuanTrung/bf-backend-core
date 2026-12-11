package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.TenantStatus;

import java.time.Instant;
import java.util.UUID;

public record TenantLockPreparationResponse(
        UUID tenantId,
        String tenantCode,
        String tenantName,
        TenantStatus targetStatus,
        String reason,
        String lockProof,
        Instant expiresAt) {}
