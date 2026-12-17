package com.bf.recipe.versioned;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public interface VersionedRecipeRepository extends JpaRepository<Recipe, UUID> {
    Optional<Recipe> findByTenantIdAndRecipeId(UUID tenantId, UUID recipeId);

    List<Recipe> findByTenantIdAndOwnerTypeAndStatus(UUID tenantId, RecipeOwnerType type, String status);

    Optional<Recipe> findFirstByTenantIdAndOwnerTypeAndOwnerIdOrderByVersionDesc(UUID tenantId, RecipeOwnerType type, UUID ownerId);

    Optional<Recipe> findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
            UUID tenantId, RecipeOwnerType type, UUID ownerId, String status, Instant at);

    List<Recipe> findByTenantIdAndOwnerTypeAndOwnerIdOrderByVersionDesc(UUID tenantId, RecipeOwnerType type, UUID ownerId);
}
