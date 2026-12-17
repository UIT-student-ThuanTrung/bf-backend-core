package com.bf.recipe.versioned;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import java.util.Optional;
import java.util.UUID;

@Transactional
public interface RecipeOptionConfigurationRepository extends JpaRepository<RecipeOptionConfiguration, UUID> {
    Optional<RecipeOptionConfiguration> findByTenantIdAndRecipeId(UUID tenantId, UUID recipeId);
}
