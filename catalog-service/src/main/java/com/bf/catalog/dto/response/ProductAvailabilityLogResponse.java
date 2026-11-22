package com.bf.catalog.dto.response;

import com.bf.catalog.entity.enums.AvailabilityAction;
import com.bf.catalog.entity.enums.UnavailableReason;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Nhật ký thay đổi trạng thái khả dụng của món")
public record ProductAvailabilityLogResponse(
        UUID id,
        UUID tenantId,
        UUID branchId,
        UUID productId,
        AvailabilityAction action,
        UnavailableReason reason,
        String reasonDetail,
        UUID actorId,
        Instant createdAt
) {}
