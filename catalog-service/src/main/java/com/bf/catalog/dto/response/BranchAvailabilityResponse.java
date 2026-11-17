package com.bf.catalog.dto.response;

import com.bf.catalog.entity.enums.UnavailableReason;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Thông tin trạng thái khả dụng của món theo chi nhánh")
public record BranchAvailabilityResponse(
        UUID id,
        UUID tenantId,
        UUID branchId,
        UUID productId,
        String productCode,
        String productName,
        boolean isAvailable,
        UnavailableReason unavailableReason,
        String reasonDetail,
        Instant availableAgainAt,
        UUID updatedBy,
        Instant updatedAt
) {}
