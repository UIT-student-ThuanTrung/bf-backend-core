package com.bf.catalog.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

@Schema(description = "Yêu cầu cấu hình kích cỡ / biến thể món ăn")
public record VariantRequest(
    @Schema(description = "Mã kích cỡ", example = "L")
    @NotBlank(message = "Size code is required")
    @Size(max = 20, message = "Size code must not exceed 20 characters")
    String sizeCode,

    @Schema(description = "Tên kích cỡ", example = "Size Lớn (L)")
    @NotBlank(message = "Size name is required")
    @Size(max = 40, message = "Size name must not exceed 40 characters")
    String sizeName,

    @Schema(description = "Giá cơ sở của biến thể (VND)", example = "41000.0")
    @NotNull(message = "Base price is required")
    @DecimalMin(value = "0.0", message = "Base price must not be negative")
    BigDecimal basePrice,

    @Schema(description = "Thứ tự hiển thị", example = "1")
    Integer sortOrder
) {}
