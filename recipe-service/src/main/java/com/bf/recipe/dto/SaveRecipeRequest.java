package com.bf.recipe.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * Request payload thiết lập hoặc cập nhật công thức cho món ăn.
 */
@Schema(description = "Yêu cầu khai báo danh sách nguyên liệu thô định lượng cho món ăn")
public record SaveRecipeRequest(
        @Schema(description = "Danh sách các nguyên liệu thô cấu thành nên món ăn", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotEmpty(message = "Danh sách nguyên liệu định lượng không được để trống")
        @Valid
        List<RecipeItemRequest> items
) {
}

