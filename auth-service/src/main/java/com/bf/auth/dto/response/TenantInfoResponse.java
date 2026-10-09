package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.TenantStatus;

import java.time.Instant;
import java.util.UUID;

public record TenantInfoResponse(
    UUID tenantId,
    String tenantCode,
    String tenantName,
    TenantStatus status,
    Instant createdAt
) {}
