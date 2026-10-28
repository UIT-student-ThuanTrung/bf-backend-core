package com.bf.catalog.entity;

import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(
        name = "option_groups",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_option_group_tenant_code", columnNames = {"tenant_id", "group_code"})
        }
)
@Data
@EqualsAndHashCode(callSuper = true)
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
public class OptionGroup extends BaseTenantEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "group_code", nullable = false, length = 30)
    private String groupCode;

    @Column(name = "group_name", nullable = false, length = 80)
    private String groupName;

    @Column(name = "selection_type", nullable = false, length = 10)
    @Builder.Default
    private String selectionType = "SINGLE"; // SINGLE, MULTI

    @Column(name = "min_select", nullable = false)
    @Builder.Default
    private int minSelect = 0;

    @Column(name = "max_select", nullable = false)
    @Builder.Default
    private int maxSelect = 1;

    @Column(name = "is_required", nullable = false)
    @Builder.Default
    private boolean isRequired = false;

    @Column(name = "sort_order", nullable = false)
    @Builder.Default
    private int sortOrder = 0;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean isActive = true;

    @OneToMany(mappedBy = "optionGroup", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<OptionItem> items = new ArrayList<>();

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
