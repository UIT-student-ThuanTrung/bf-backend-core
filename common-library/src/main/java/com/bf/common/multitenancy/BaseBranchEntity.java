package com.bf.common.multitenancy;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;
import lombok.Getter;
import lombok.Setter;

import java.util.UUID;

/**
 * Lớp cơ sở cho các Entity nghiệp vụ vận hành đa chi nhánh (Multi-branch).
 * Tự động kế thừa tenantId từ BaseTenantEntity và bổ sung branchId.
 */
@MappedSuperclass
@Getter
@Setter
public abstract class BaseBranchEntity extends BaseTenantEntity {

    @Column(name = "branch_id")
    private UUID branchId;
}
