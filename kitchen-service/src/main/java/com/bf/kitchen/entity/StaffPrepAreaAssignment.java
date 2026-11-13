package com.bf.kitchen.entity;

import com.bf.common.multitenancy.BaseBranchEntity;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "staff_prep_area_assignments",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_staff_prep_assignment", columnNames = {"tenant_id", "branch_id", "user_id", "prep_area_id"})
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
@ToString(exclude = "prepArea")
@EqualsAndHashCode(callSuper = true, exclude = "prepArea")
public class StaffPrepAreaAssignment extends BaseBranchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "prep_area_id", nullable = false)
    private PrepArea prepArea;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
