package com.bf.recipe.versioned;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface RecipeOptionConfigurationRepository extends JpaRepository<RecipeOptionConfiguration, UUID> {
    Optional<RecipeOptionConfiguration> findByTenantIdAndRecipeId(UUID tenantId, UUID recipeId);
}
