package com.bf.catalog.entity;

import com.bf.catalog.dto.options.OptionsConfig;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.*;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "products")
@Data
@EqualsAndHashCode(callSuper = true)
@NoArgsConstructor
public class Product extends BaseTenantEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id", nullable = false)
    private Category category;

    @Column(name = "product_code", nullable = false, length = 50)
    private String productCode;

    @Column(name = "product_name", nullable = false, length = 150)
    private String productName;

    @Column(name = "price", nullable = false, precision = 12, scale = 2)
    private BigDecimal price;

    @Column(name = "unit", nullable = false, length = 30)
    private String unit;

    @Column(name = "image_url", length = 255)
    private String imageUrl;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "options_config", columnDefinition = "jsonb")
    private OptionsConfig optionsConfig;

    @Column(name = "is_topping", nullable = false)
    private boolean isTopping = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private ProductStatus status = ProductStatus.ACTIVE;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public boolean getIsTopping() {
        return isTopping;
    }

    public void setIsTopping(boolean isTopping) {
        this.isTopping = isTopping;
    }

    @Builder
    public Product(UUID id, UUID tenantId, Category category, String productCode, String productName, BigDecimal price, String unit, String imageUrl, OptionsConfig optionsConfig, Boolean isTopping, ProductStatus status, Instant createdAt, Instant updatedAt) {
        this.setTenantId(tenantId);
        this.id = id;
        this.category = category;
        this.productCode = productCode;
        this.productName = productName;
        this.price = price;
        this.unit = unit;
        this.imageUrl = imageUrl;
        this.optionsConfig = optionsConfig;
        this.isTopping = isTopping != null ? isTopping : false;
        this.status = status != null ? status : ProductStatus.ACTIVE;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }
}
