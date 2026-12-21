package com.bf.kitchen.entity;

import jakarta.persistence.Column;
import com.bf.common.multitenancy.BaseBranchEntity;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenOrderType;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import jakarta.persistence.CascadeType;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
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
import org.hibernate.annotations.UpdateTimestamp;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.time.LocalDate;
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

    @Builder.Default
    @Column(name = "service_mode", nullable = false, length = 12)
    private String serviceMode = "KDS";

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
        if (this.eventId == null) {
            this.eventId = UUID.randomUUID();
        }
        if (this.ticketNumber == null || this.ticketNumber.isBlank()) {
            String shortId = this.id.toString().substring(0, 6).toUpperCase();
            this.ticketNumber = (this.orderType == KitchenOrderType.TAKEAWAY && this.queueNo != null)
                    ? "#M-" + this.queueNo
                    : "#B-" + shortId;
        }
        if (this.receivedAt == null) {
            this.receivedAt = Instant.now();
        }
        if (this.sequenceNo == null) {
            this.sequenceNo = System.currentTimeMillis();
        }
        if ((this.orderCode == null || this.orderCode.isBlank()) && this.orderId != null) {
            this.orderCode = "ORD-" + this.orderId.toString().substring(0, 8).toUpperCase();
        }
    }

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "batch_id", nullable = false)
    private UUID batchId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "prep_area_id", nullable = false)
    private PrepArea prepArea;

    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "ticket_number", length = 30)
    private String ticketNumber;

    @Column(name = "order_code", length = 40)
    private String orderCode;

    @Column(name = "sequence_no")
    private Long sequenceNo;

    @Builder.Default
    @Column(name = "fallback_print_triggered", nullable = false)
    private boolean fallbackPrintTriggered = false;

    @Builder.Default
    @Column(name = "has_unacknowledged_alert", nullable = false)
    private boolean hasUnacknowledgedAlert = false;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "order_type", nullable = false, length = 20)
    private KitchenOrderType orderType = KitchenOrderType.DINE_IN;

    @Column(name = "table_id")
    private UUID tableId;

    @Column(name = "table_name", length = 100)
    private String tableName;

    @Column(name = "queue_no", length = 30)
    private String queueNo;

    @Column(name = "business_date")
    private LocalDate businessDate;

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

    @Column(name = "printed_at")
    private Instant printedAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Builder.Default
    @OneToMany(mappedBy = "ticket", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<KitchenTicketItem> items = new ArrayList<>();

    public UUID getPrepAreaId() {
        return prepArea != null ? prepArea.getId() : null;
    }

    public void updateStatusFromItems() {
        if (items == null || items.isEmpty()) {
            return;
        }
        boolean allCancelled = true;
        boolean allServedOrCancelled = true;
        boolean allDoneOrServedOrCancelled = true;
        boolean hasInProgress = false;
        boolean hasQueued = false;

        for (KitchenTicketItem item : items) {
            KitchenItemStatus s = item.getStatus();
            if (s != KitchenItemStatus.CANCELLED) {
                allCancelled = false;
            }
            if (s == KitchenItemStatus.IN_PROGRESS) {
                hasInProgress = true;
            } else if (s == KitchenItemStatus.QUEUED) {
                hasQueued = true;
            }
            if (s != KitchenItemStatus.SERVED && s != KitchenItemStatus.CANCELLED) {
                allServedOrCancelled = false;
            }
            if (s != KitchenItemStatus.DONE && s != KitchenItemStatus.SERVED && s != KitchenItemStatus.CANCELLED) {
                allDoneOrServedOrCancelled = false;
            }
        }

        Instant now = Instant.now();
        if (allCancelled) {
            this.status = KitchenTicketStatus.CANCELLED;
        } else if (allServedOrCancelled) {
            this.status = KitchenTicketStatus.SERVED;
            if (this.servedAt == null) {
                this.servedAt = now;
            }
        } else if (allDoneOrServedOrCancelled) {
            this.status = KitchenTicketStatus.READY;
            if (this.startedAt == null) {
                this.startedAt = now;
            }
            if (this.completedAt == null) {
                this.completedAt = now;
            }
        } else if (hasInProgress) {
            this.status = KitchenTicketStatus.IN_PROGRESS;
            if (this.startedAt == null) {
                this.startedAt = now;
            }
        } else if (hasQueued) {
            this.status = KitchenTicketStatus.QUEUED;
        }
    }
}
