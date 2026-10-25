package com.bf.recipe.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Request payload cho từng nguyên liệu trong công thức định lượng.
 */
@Schema(description = "Thông tin khai báo định lượng cho một nguyên liệu thô")
public record RecipeItemRequest(
        @Schema(description = "ID của nguyên liệu thô (từ inventory-service)", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "Mã nguyên liệu (rawMaterialId) không được để trống")
        UUID rawMaterialId,

        @Schema(description = "Định lượng tiêu hao cho 1 suất món ăn (Gross Quantity)", example = "30.0", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "Định lượng nguyên liệu không được để trống")
        @Positive(message = "Định lượng nguyên liệu phải lớn hơn 0")
        BigDecimal quantity,

        @Schema(description = "Đơn vị đo lường trong công thức (vd: g, ml, quả)", example = "g", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Đơn vị định lượng không được để trống")
        String unit,

        @Schema(description = "Hệ số quy đổi tuỳ biến (nếu dùng đơn vị đếm rời như 1 hộp = 8 miếng)", example = "1.0")
        @Positive(message = "Hệ số quy đổi tuỳ biến phải lớn hơn 0 nếu được cung cấp")
        BigDecimal customFactor
) {
    public RecipeItemRequest(UUID rawMaterialId, BigDecimal quantity, String unit) {
        this(rawMaterialId, quantity, unit, null);
    }
}

