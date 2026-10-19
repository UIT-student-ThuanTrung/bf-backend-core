package com.bf.recipe.dto;

import java.util.List;
import java.util.UUID;

/**
 * Command thiết lập / cập nhật toàn bộ công thức định lượng cho một món ăn.
 */
public record SaveProductRecipeCommand(
        UUID sellingProductId,
        List<RecipeItemCommand> items
) {
}

