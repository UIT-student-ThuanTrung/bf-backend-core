package com.bf.catalog.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

@Schema(description = "Yêu cầu kiểm tra khả dụng hàng loạt món cho chi nhánh")
public record BatchAvailabilityCheckRequest(
        @NotNull(message = "branchId is required")
        UUID branchId,

        @NotEmpty(message = "productIds cannot be empty")
        List<UUID> productIds
) {}
