package com.bf.table.entity;

import com.bf.common.multitenancy.BaseBranchEntity;
import com.bf.table.entity.enums.TableShape;
import com.bf.table.entity.enums.TableStatus;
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
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "tables",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_table_tenant_branch_code", columnNames = {"tenant_id", "branch_id", "table_code"})
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
@ToString(exclude = "area")
@EqualsAndHashCode(callSuper = true, exclude = "area")
public class DiningTable extends BaseBranchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "area_id", nullable = false)
    private Area area;

    @Column(name = "table_code", nullable = false, length = 30)
    private String tableCode;

    @Column(name = "table_name", nullable = false, length = 100)
    private String tableName;

    @Builder.Default
    @Column(name = "capacity", nullable = false)
    private int capacity = 4;

    @Builder.Default
    @Column(name = "pos_x", nullable = false)
    private int posX = 0;

    @Builder.Default
    @Column(name = "pos_y", nullable = false)
    private int posY = 0;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "shape", nullable = false, length = 20)
    private TableShape shape = TableShape.SQUARE;

    @Builder.Default
    @Column(name = "rotation", nullable = false)
    private int rotation = 0;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private TableStatus status = TableStatus.AVAILABLE;

    @Column(name = "current_order_id")
    private UUID currentOrderId;

    @Column(name = "current_order_code", length = 50)
    private String currentOrderCode;

    @Builder.Default
    @Column(name = "current_amount", nullable = false, precision = 14, scale = 0)
    private BigDecimal currentAmount = BigDecimal.ZERO;

    @Column(name = "occupied_at")
    private Instant occupiedAt;

    @Version
    @Builder.Default
    @Column(name = "version", nullable = false)
    private Integer version = 0;

    @Builder.Default
    @Column(name = "claim_epoch", nullable = false)
    private Long claimEpoch = 0L;

    @Builder.Default
    @Column(name = "order_version", nullable = false)
    private Integer orderVersion = 0;

    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private boolean isActive = true;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
