package com.bf.catalog.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

@Schema(description = "Yêu cầu tra cứu trạng thái khả dụng chi nhánh hàng loạt theo món và danh mục")
public record BatchBranchAvailabilityRequest(
        @NotNull(message = "branchId is required")
        UUID branchId,

        List<UUID> productIds,

        List<UUID> categoryIds
) {}
