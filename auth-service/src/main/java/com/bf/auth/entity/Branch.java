package com.bf.auth.entity;

import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "branches",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_branch_tenant_code", columnNames = {"tenant_id", "branch_code"})
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class Branch extends BaseTenantEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "branch_code", nullable = false, length = 30)
    private String branchCode;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @Column(name = "address", length = 255)
    private String address;

    @Column(name = "phone", length = 15)
    private String phone;

    @Column(name = "timezone", nullable = false, length = 40)
    private String timezone = "Asia/Ho_Chi_Minh";

    @Column(name = "is_default", nullable = false)
    private boolean isDefault = false;

    @Column(name = "status", nullable = false, length = 20)
    private String status = "ACTIVE";

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Builder
    public Branch(UUID id, UUID tenantId, String branchCode, String name, String address,
                  String phone, String timezone, Boolean isDefault, String status,
                  Instant createdAt, Instant updatedAt) {
        this.id = id;
        setTenantId(tenantId);
        this.branchCode = branchCode;
        this.name = name;
        this.address = address;
        this.phone = phone;
        this.timezone = timezone != null ? timezone : "Asia/Ho_Chi_Minh";
        this.isDefault = isDefault != null ? isDefault : false;
        this.status = status != null ? status : "ACTIVE";
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        if (this.updatedAt == null) {
            this.updatedAt = now;
        }
        if (this.status == null) {
            this.status = "ACTIVE";
        }
        if (this.timezone == null) {
            this.timezone = "Asia/Ho_Chi_Minh";
        }
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
