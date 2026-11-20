package com.bf.kitchen.entity;

import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "kitchen_ticket_items")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
public class KitchenTicketItem extends BaseTenantEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false)
    private KitchenTicket ticket;

    @Column(name = "part_id", nullable = false)
    private UUID partId;

    @Column(name = "order_item_id", nullable = false)
    private UUID orderItemId;

    @Column(name = "quantity", nullable = false)
    private int quantity;

    @Column(name = "item_name", length = 255)
    private String itemName;

    @Builder.Default
    @Column(name = "status", nullable = false, length = 20)
    private String status = "QUEUED";

    @Column(name = "note", length = 255)
    private String note;

    @Column(name = "references_json", columnDefinition = "jsonb")
    private String referencesJson;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
