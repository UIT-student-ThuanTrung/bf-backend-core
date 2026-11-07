package com.bf.recipe.versioned;

import org.springframework.data.jpa.repository.JpaRepository;
import java.time.Instant;
import java.util.*;

public interface VersionedRecipeRepository extends JpaRepository<Recipe, UUID> {
    Optional<Recipe> findFirstByTenantIdAndOwnerTypeAndOwnerIdOrderByVersionDesc(UUID tenantId, RecipeOwnerType type, UUID ownerId);
    Optional<Recipe> findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
            UUID tenantId, RecipeOwnerType type, UUID ownerId, String status, Instant at);
    List<Recipe> findByTenantIdAndOwnerTypeAndOwnerIdOrderByVersionDesc(UUID tenantId, RecipeOwnerType type, UUID ownerId);
}
