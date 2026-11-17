package com.bf.kitchen.client.dto;

import java.time.Instant;
import java.util.UUID;

public record UpdateBranchAvailabilityClientRequest(
        UUID branchId,
        Boolean isAvailable,
        String unavailableReason,
        String reasonDetail,
        Instant availableAgainAt,
        Boolean autoResumeOnNewDay
) {}
