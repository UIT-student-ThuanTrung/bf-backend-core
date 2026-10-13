package com.bf.catalog.dto.options;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

@Schema(description = "Cấu hình mức đường")
public record SugarOption(
    @Schema(description = "Mức đường", example = "100%")
    @NotBlank(message = "Sugar level is required")
    String level,

    @Schema(description = "Là mức đường mặc định", example = "true")
    boolean isDefault
) {}
