package com.bf.kitchen.entity;

import jakarta.persistence.Column;
import com.bf.common.multitenancy.BaseBranchEntity;
import jakarta.persistence.CascadeType;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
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
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(
        name = "prep_areas",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_prep_area_tenant_branch_code",
                        columnNames = {"tenant_id", "branch_id", "area_code"})
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
@ToString(exclude = "mappings")
@EqualsAndHashCode(callSuper = true, exclude = "mappings")
public class PrepArea extends BaseBranchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "area_code", nullable = false, length = 30)
    private String areaCode;

    @Column(name = "area_name", nullable = false, length = 100)
    private String areaName;

    @Column(name = "printer_name", length = 60)
    private String printerName;

    @Column(name = "printer_id")
    private UUID printerId;

    @Column(name = "printer_ip", length = 45)
    private String printerIp;

    @Builder.Default
    @Column(name = "service_mode", nullable = false, length = 12)
    private String serviceMode = "KDS";

    @Builder.Default
    @Column(name = "printer_port")
    private Integer printerPort = 9100;

    @Column(name = "kds_device_id")
    private UUID kdsDeviceId;

    @Builder.Default
    @Column(name = "is_default", nullable = false)
    private boolean isDefault = false;

    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private boolean isActive = true;

    @Builder.Default
    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Builder.Default
    @OneToMany(mappedBy = "prepArea", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<PrepAreaProductMapping> mappings = new ArrayList<>();
}
