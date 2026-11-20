package com.bf.kitchen.entity;

import com.bf.common.multitenancy.BaseBranchEntity;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "kitchen_tickets")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
public class KitchenTicket extends BaseBranchEntity {

    @Id
    @Column(name = "ticket_id")
    private UUID ticketId;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "batch_id", nullable = false)
    private UUID batchId;

    @Column(name = "prep_area_id", nullable = false)
    private UUID prepAreaId;

    @Builder.Default
    @Column(name = "order_type", nullable = false, length = 20)
    private String orderType = "DINE_IN";

    @Column(name = "queue_no", length = 10)
    private String queueNo;

    @Column(name = "business_date")
    private LocalDate businessDate;

    @Builder.Default
    @Column(name = "status", nullable = false, length = 20)
    private String status = "QUEUED";

    @Column(name = "printed_at")
    private Instant printedAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Builder.Default
    @OneToMany(mappedBy = "ticket", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<KitchenTicketItem> items = new ArrayList<>();

    public void updateStatusFromItems() {
        if (items.isEmpty()) {
            return;
        }
        boolean allDoneOrCancelled = true;
        boolean hasInProgress = false;
        boolean hasQueued = false;

        for (KitchenTicketItem item : items) {
            String s = item.getStatus();
            if ("IN_PROGRESS".equals(s)) {
                hasInProgress = true;
            } else if ("QUEUED".equals(s)) {
                hasQueued = true;
            }
            if (!"DONE".equals(s) && !"CANCELLED".equals(s)) {
                allDoneOrCancelled = false;
            }
        }

        if (allDoneOrCancelled) {
            this.status = "DONE";
        } else if (hasInProgress) {
            this.status = "IN_PROGRESS";
        } else if (hasQueued) {
            this.status = "QUEUED";
        }
    }
}
