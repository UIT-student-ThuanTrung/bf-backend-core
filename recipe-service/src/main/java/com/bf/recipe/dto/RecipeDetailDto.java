package com.bf.recipe.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * DTO chi tiết công thức định lượng hoàn chỉnh của một món ăn.
 */
public record RecipeDetailDto(
        UUID sellingProductId,
        String productCode,
        String productName,
        String productUnit,
        Instant updatedAt,
        List<RecipeItemDetailDto> items
) {
}

