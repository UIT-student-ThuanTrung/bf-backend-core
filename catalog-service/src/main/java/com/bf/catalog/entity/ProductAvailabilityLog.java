package com.bf.catalog.entity;

import com.bf.catalog.entity.enums.AvailabilityAction;
import com.bf.catalog.entity.enums.UnavailableReason;
import com.bf.common.multitenancy.BaseBranchEntity;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "product_availability_logs")
@Data
@EqualsAndHashCode(callSuper = true)
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
public class ProductAvailabilityLog extends BaseBranchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Enumerated(EnumType.STRING)
    @Column(name = "action", nullable = false, length = 30)
    private AvailabilityAction action;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason", length = 60)
    private UnavailableReason reason;

    @Column(name = "reason_detail", length = 255)
    private String reasonDetail;

    @Column(name = "actor_id")
    private UUID actorId;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
