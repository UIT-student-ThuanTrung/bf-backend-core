package com.bf.recipe.versioned;

import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.*;
import lombok.*;
import java.util.UUID;

/** Immutable JSON document saved atomically with its owning recipe version. */
@Entity @Table(name = "recipe_option_configurations") @Getter @Setter @NoArgsConstructor
public class RecipeOptionConfiguration extends BaseTenantEntity {
    @Id @Column(name = "recipe_id") private UUID recipeId;
    @Column(nullable = false, columnDefinition = "text") private String configuration;
}
