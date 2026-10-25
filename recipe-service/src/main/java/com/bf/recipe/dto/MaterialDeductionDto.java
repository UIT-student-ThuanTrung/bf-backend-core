package com.bf.recipe.dto;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * DTO chứa kết quả tính toán lượng nguyên liệu thô cần trừ kho khi bán N phần món ăn.
 */
public record MaterialDeductionDto(
        UUID rawMaterialId,
        String rawMaterialName,
        BigDecimal totalRecipeQuantity,
        String recipeUnit,
        BigDecimal totalStockDeduction,
        String stockUnit
) {
}

