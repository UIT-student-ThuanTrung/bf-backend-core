package com.bf.common.multitenancy;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

/**
 * Lớp cơ sở cho các Entity nghiệp vụ vận hành đa chi nhánh (Multi-branch).
 * Tự động kế thừa tenantId từ BaseTenantEntity và bổ sung branchId.
 */
@MappedSuperclass
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
public abstract class BaseBranchEntity extends BaseTenantEntity {

    @Column(name = "branch_id")
    private UUID branchId;
}
