package com.bf.recipe.versioned;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface RecipeLineRepository extends JpaRepository<RecipeLine, UUID> {
    List<RecipeLine> findByTenantIdAndRecipeIdOrderByIngredientId(UUID tenantId, UUID recipeId);
}
