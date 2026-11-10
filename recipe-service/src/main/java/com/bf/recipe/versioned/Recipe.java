package com.bf.recipe.versioned;

import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "recipes", uniqueConstraints = @UniqueConstraint(name = "uk_recipe_owner_version",
        columnNames = {"tenant_id", "owner_type", "owner_id", "version"}))
@Getter @Setter @NoArgsConstructor
public class Recipe extends BaseTenantEntity {
    @Id @Column(name = "recipe_id") private UUID recipeId;
    @Enumerated(EnumType.STRING) @Column(name = "owner_type", nullable = false, length = 30)
    private RecipeOwnerType ownerType;
    @Column(name = "owner_id", nullable = false) private UUID ownerId;
    @Column(nullable = false) private int version;
    @Column(name = "effective_from", nullable = false) private Instant effectiveFrom;
    @Column(nullable = false, length = 10) private String status;
    @Column(name = "output_quantity", precision = 12, scale = 3) private java.math.BigDecimal outputQuantity;
    @Column(name = "output_unit", length = 30) private String outputUnit;
}
