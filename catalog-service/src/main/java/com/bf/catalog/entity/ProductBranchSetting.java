package com.bf.catalog.entity;

import com.bf.catalog.entity.enums.UnavailableReason;
import com.bf.common.multitenancy.BaseBranchEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.DynamicUpdate;
import java.math.BigDecimal;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@DynamicUpdate
@Table(
        name = "product_branch_settings",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_product_branch", columnNames = {"tenant_id", "branch_id", "product_id"})
        }
)
@Data
@EqualsAndHashCode(callSuper = true)
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
public class ProductBranchSetting extends BaseBranchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Builder.Default
    @Column(name = "is_available", nullable = false)
    private Boolean isAvailable = true;

    @Column(name = "menu_available")
    private Boolean menuAvailable;

    @Column(name = "menu_price", precision = 12, scale = 0)
    private BigDecimal menuPrice;

    public boolean allowsSale() {
        return Boolean.TRUE.equals(isAvailable) && !Boolean.FALSE.equals(menuAvailable);
    }

    @Enumerated(EnumType.STRING)
    @Column(name = "unavailable_reason", length = 60)
    private UnavailableReason unavailableReason;

    @Column(name = "reason_detail", length = 255)
    private String reasonDetail;

    @Column(name = "available_again_at")
    private Instant availableAgainAt;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
