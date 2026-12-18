package com.bf.auth.entity;

import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "branch_bank_hub_connections")
@Getter
@NoArgsConstructor
public class BranchBankHubConnection extends BaseTenantEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, updatable = false)
    private UUID branchId;

    @Column(nullable = false, updatable = false)
    private UUID companyXid;

    @Setter
    private UUID accountXid;

    @Column(nullable = false, updatable = false)
    private boolean sandbox;

    public BranchBankHubConnection(UUID tenant, UUID branch, UUID companyXid, boolean sandbox) {
        setTenantId(tenant);
        branchId = branch;
        this.companyXid = companyXid;
        this.sandbox = sandbox;
    }
}
