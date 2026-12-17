package com.bf.recipe.versioned;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.UUID;

@Transactional
public interface RecipeLineRepository extends JpaRepository<RecipeLine, UUID> {
    List<RecipeLine> findByTenantIdAndRecipeIdOrderByIngredientId(UUID tenantId, UUID recipeId);
}
