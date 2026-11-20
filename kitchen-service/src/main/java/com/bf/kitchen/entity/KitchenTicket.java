package com.bf.kitchen.entity;

import com.bf.common.multitenancy.BaseBranchEntity;
import com.bf.kitchen.entity.enums.KitchenOrderType;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(
        name = "kitchen_tickets",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_kitchen_ticket_event", columnNames = {"tenant_id", "branch_id", "event_id"})
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
@ToString(exclude = {"prepArea", "items"})
@EqualsAndHashCode(callSuper = true, exclude = {"prepArea", "items"})
public class KitchenTicket extends BaseBranchEntity implements Persistable<UUID> {

    @Id
    private UUID id;

    @Transient
    @Builder.Default
    private boolean isNew = true;

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostPersist
    @PostLoad
    void markNotNew() {
        this.isNew = false;
    }

    @PrePersist
    void prePersistKitchenTicket() {
        if (this.id == null) {
            this.id = UUID.randomUUID();
        }
    }

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "batch_id", nullable = false)
    private UUID batchId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "prep_area_id", nullable = false)
    private PrepArea prepArea;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "ticket_number", nullable = false, length = 30)
    private String ticketNumber;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "order_type", nullable = false, length = 20)
    private KitchenOrderType orderType = KitchenOrderType.DINE_IN;

    @Column(name = "table_id")
    private UUID tableId;

    @Column(name = "table_name", length = 50)
    private String tableName;

    @Column(name = "queue_no", length = 30)
    private String queueNo;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private KitchenTicketStatus status = KitchenTicketStatus.QUEUED;

    @Builder.Default
    @Column(name = "warning_threshold_minutes", nullable = false)
    private Integer warningThresholdMinutes = 15;

    @Builder.Default
    @Column(name = "received_at", nullable = false)
    private Instant receivedAt = Instant.now();

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "served_at")
    private Instant servedAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Builder.Default
    @OneToMany(mappedBy = "ticket", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<KitchenTicketItem> items = new ArrayList<>();
}
