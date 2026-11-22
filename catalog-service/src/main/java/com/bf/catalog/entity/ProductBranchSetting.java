package com.bf.catalog.entity;

import com.bf.catalog.entity.enums.UnavailableReason;
import com.bf.common.multitenancy.BaseBranchEntity;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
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
