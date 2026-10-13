package com.bf.catalog.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

@Schema(description = "Cập nhật nhanh trạng thái món ăn")
public record ProductStatusUpdateRequest(
    @Schema(description = "Trạng thái mới của món", example = "OUT_OF_STOCK", allowableValues = {"ACTIVE", "OUT_OF_STOCK", "INACTIVE"})
    @NotBlank(message = "Status is required")
    @Pattern(regexp = "^(ACTIVE|OUT_OF_STOCK|INACTIVE)$", message = "Status must be ACTIVE, OUT_OF_STOCK, or INACTIVE")
    String status
) {}
