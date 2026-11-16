package com.bf.kitchen.entity;

import com.bf.common.multitenancy.BaseBranchEntity;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "kitchen_status_history")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
@ToString(exclude = "ticketItem")
@EqualsAndHashCode(callSuper = true, exclude = "ticketItem")
public class KitchenStatusHistory extends BaseBranchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_item_id", nullable = false)
    private KitchenTicketItem ticketItem;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", nullable = false, length = 20)
    private KitchenItemStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false, length = 20)
    private KitchenItemStatus toStatus;

    @Column(name = "actor_id", nullable = false)
    private UUID actorId;

    @Column(name = "actor_name", length = 100)
    private String actorName;

    @Builder.Default
    @Column(name = "is_undo", nullable = false)
    private boolean isUndo = false;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
