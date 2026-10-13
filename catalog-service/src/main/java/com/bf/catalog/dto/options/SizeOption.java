package com.bf.catalog.dto.options;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

@Schema(description = "Cấu hình kích cỡ món ăn")
public record SizeOption(
    @Schema(description = "Mã kích cỡ", example = "M")
    @NotBlank(message = "Size code is required")
    String code,

    @Schema(description = "Tên kích cỡ hiển thị", example = "Size Vừa (M)")
    @NotBlank(message = "Size name is required")
    String name,

    @Schema(description = "Giá phụ thu cộng thêm (VND)", example = "0.0")
    @NotNull(message = "Extra price is required")
    BigDecimal extraPrice,

    @Schema(description = "Là kích cỡ mặc định", example = "true")
    boolean isDefault
) {}
