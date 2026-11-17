package com.bf.kitchen.client.dto;

import java.time.Instant;
import java.util.UUID;

public record BranchAvailabilityClientDto(
        UUID id,
        UUID tenantId,
        UUID branchId,
        UUID productId,
        String productCode,
        String productName,
        boolean isAvailable,
        String unavailableReason,
        String reasonDetail,
        Instant availableAgainAt,
        UUID updatedBy,
        Instant updatedAt
) {}
