package com.bf.recipe.entity;

import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Entity định lượng công thức nguyên liệu thô (BOM - Bill of Materials).
 * Ánh xạ bảng product_recipes theo CSDL Chuẩn hoá v4.
 */
@Entity
@Table(
        name = "product_recipes",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_recipe_tenant_product_material",
                        columnNames = {"tenant_id", "selling_product_id", "raw_material_id"}
                )
        },
        indexes = {
                @Index(name = "idx_recipe_tenant_product", columnList = "tenant_id, selling_product_id")
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProductRecipe extends BaseTenantEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "selling_product_id", nullable = false)
    private UUID sellingProductId;

    @Column(name = "raw_material_id", nullable = false)
    private UUID rawMaterialId;

    @Column(name = "quantity", nullable = false, precision = 12, scale = 3)
    private BigDecimal quantity;

    @Column(name = "unit", nullable = false, length = 30)
    private String unit;

    @Column(name = "conversion_factor", nullable = false, precision = 12, scale = 4)
    @Builder.Default
    private BigDecimal conversionFactor = new BigDecimal("1.0000");

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    public void onPrePersist() {
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        if (this.updatedAt == null) {
            this.updatedAt = now;
        }
        if (this.conversionFactor == null) {
            this.conversionFactor = new BigDecimal("1.0000");
        }
    }

    @PreUpdate
    public void onPreUpdate() {
        this.updatedAt = Instant.now();
    }
}

