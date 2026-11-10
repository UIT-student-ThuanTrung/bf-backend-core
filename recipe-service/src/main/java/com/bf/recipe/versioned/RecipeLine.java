package com.bf.recipe.versioned;

import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.util.UUID;

@Entity @Table(name = "recipe_lines", uniqueConstraints = @UniqueConstraint(name = "uk_recipe_line_ingredient",
        columnNames = {"tenant_id", "recipe_id", "ingredient_id"}))
@Getter @Setter @NoArgsConstructor
public class RecipeLine extends BaseTenantEntity {
    @Column(name = "ingredient_kind", nullable = false, length = 15) private String ingredientKind = "RAW";
    @Id @Column(name = "recipe_line_id") private UUID recipeLineId;
    @Column(name = "recipe_id", nullable = false) private UUID recipeId;
    @Column(name = "ingredient_id", nullable = false) private UUID ingredientId;
    @Column(nullable = false, precision = 12, scale = 3) private BigDecimal quantity;
    @Column(nullable = false, length = 30) private String unit;
    @Column(name = "waste_pct", nullable = false, precision = 5, scale = 2) private BigDecimal wastePct;
    @Column(name = "stock_unit", nullable = false, length = 30) private String stockUnit;
    @Column(name = "conversion_factor", nullable = false, precision = 12, scale = 4) private BigDecimal conversionFactor;
}
