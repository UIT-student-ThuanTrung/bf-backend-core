package com.bf.recipe.dto;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * DTO chi tiết một nguyên liệu trong công thức (kết hợp góc nhìn bếp và góc nhìn kho).
 */
public record RecipeItemDetailDto(
        UUID rawMaterialId,
        String rawMaterialCode,
        String rawMaterialName,
        BigDecimal recipeQuantity,
        String recipeUnit,
        String stockUnit,
        BigDecimal conversionFactor,
        BigDecimal stockEquivalentQuantity
) {
}

