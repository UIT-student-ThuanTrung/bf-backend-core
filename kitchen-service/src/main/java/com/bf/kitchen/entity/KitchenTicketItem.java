package com.bf.kitchen.entity;

import com.bf.common.multitenancy.BaseBranchEntity;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import jakarta.persistence.CascadeType;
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
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(
        name = "kitchen_ticket_items",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_kitchen_ticket_order_item",
                        columnNames = {"tenant_id", "branch_id", "ticket_id", "order_item_id"})
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
@ToString(exclude = {"ticket", "history"})
@EqualsAndHashCode(callSuper = true, exclude = {"ticket", "history"})
public class KitchenTicketItem extends BaseBranchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false)
    private KitchenTicket ticket;

    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "part_id")
    private UUID partId;

    @Column(name = "order_item_id", nullable = false)
    private UUID orderItemId;

    @Column(name = "serving_table_id")
    private UUID servingTableId;

    @Column(name = "serving_table_name")
    private String servingTableName;

    @Column(name = "table_revision")
    private Long tableRevision;

    @Column(name = "product_name", nullable = false, length = 150)
    private String productName;

    @Column(name = "variant_id")
    private UUID variantId;

    @Column(name = "variant_name", length = 100)
    private String variantName;

    @Builder.Default
    @Column(name = "quantity", nullable = false)
    private int quantity = 1;

    @Column(name = "options_summary", columnDefinition = "TEXT")
    private String optionsSummary;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "options_json", columnDefinition = "jsonb")
    private String optionsJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "references_json", columnDefinition = "jsonb")
    private String referencesJson;

    @Column(name = "note", length = 255)
    private String note;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private KitchenItemStatus status = KitchenItemStatus.QUEUED;

    @Enumerated(EnumType.STRING)
    @Column(name = "previous_status", length = 20)
    private KitchenItemStatus previousStatus;

    @Column(name = "last_status_changed_at")
    private Instant lastStatusChangedAt;

    @Builder.Default
    @Column(name = "received_at", nullable = false)
    private Instant receivedAt = Instant.now();

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "served_at")
    private Instant servedAt;

    @Column(name = "cancel_reason", length = 255)
    private String cancelReason;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Builder.Default
    @Column(name = "is_modified", nullable = false)
    private boolean modified = false;

    @Column(name = "modification_summary", columnDefinition = "TEXT")
    private String modificationSummary;

    @Column(name = "modified_at")
    private Instant modifiedAt;

    @Column(name = "alert_acknowledged_at")
    private Instant alertAcknowledgedAt;

    @Column(name = "alert_acknowledged_by")
    private UUID alertAcknowledgedBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Builder.Default
    @OneToMany(mappedBy = "ticketItem", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<KitchenStatusHistory> history = new ArrayList<>();
}
