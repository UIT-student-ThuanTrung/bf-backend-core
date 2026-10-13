package com.bf.catalog.dto.options;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

@Schema(description = "Cấu hình mức đá")
public record IceOption(
    @Schema(description = "Mức đá", example = "100%")
    @NotBlank(message = "Ice level is required")
    String level,

    @Schema(description = "Là mức đá mặc định", example = "true")
    boolean isDefault
) {}
