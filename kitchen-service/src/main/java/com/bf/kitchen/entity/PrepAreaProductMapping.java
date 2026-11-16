package com.bf.kitchen.entity;

import com.bf.common.multitenancy.BaseBranchEntity;
import com.bf.kitchen.entity.enums.PrepTargetType;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "prep_area_product_mappings",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_prep_mapping_tenant_branch_target", columnNames = {"tenant_id", "branch_id", "target_type", "target_id"})
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
@ToString(exclude = "prepArea")
@EqualsAndHashCode(callSuper = true, exclude = "prepArea")
public class PrepAreaProductMapping extends BaseBranchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "prep_area_id", nullable = false)
    private PrepArea prepArea;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_type", nullable = false, length = 20)
    private PrepTargetType targetType;

    @Column(name = "target_id", nullable = false)
    private UUID targetId;

    @Builder.Default
    @Column(name = "priority", nullable = false)
    private int priority = 0;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
