package com.bf.catalog.entity;

import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "product_variants",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_variant_product_size", columnNames = {"product_id", "size_code"})
        }
)
@Data
@EqualsAndHashCode(callSuper = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProductVariant extends BaseTenantEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Column(name = "size_code", nullable = false, length = 20)
    private String sizeCode;

    @Column(name = "size_name", nullable = false, length = 40)
    private String sizeName;

    @Column(name = "base_price", nullable = false, precision = 14, scale = 0)
    private BigDecimal basePrice;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @Column(name = "is_active", nullable = false)
    private boolean isActive = true;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Builder
    public ProductVariant(UUID id, UUID tenantId, Product product, String sizeCode, String sizeName,
                          BigDecimal basePrice, Integer sortOrder, Boolean isActive,
                          Instant createdAt, Instant updatedAt) {
        this.id = id;
        setTenantId(tenantId);
        this.product = product;
        this.sizeCode = sizeCode;
        this.sizeName = sizeName;
        this.basePrice = basePrice;
        this.sortOrder = sortOrder != null ? sortOrder : 0;
        this.isActive = isActive != null ? isActive : true;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }
}
