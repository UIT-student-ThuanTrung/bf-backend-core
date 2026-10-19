package com.bf.recipe.dto;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Command đại diện cho một dòng nguyên liệu thô khi thiết lập công thức.
 */
public record RecipeItemCommand(
        UUID rawMaterialId,
        BigDecimal quantity,
        String unit,
        BigDecimal customFactor
) {
    public RecipeItemCommand(UUID rawMaterialId, BigDecimal quantity, String unit) {
        this(rawMaterialId, quantity, unit, null);
    }
}

