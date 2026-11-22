package com.bf.order.security;

import java.util.Objects;
import java.util.UUID;

/** Trusted, immutable tenant/branch scope for RLS-scoped database execution (user requests and internal service calls). */
public record TenantBranchScope(UUID tenantId, UUID branchId) {
    public TenantBranchScope {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(branchId, "branchId");
    }

    public boolean sameBranch(TenantBranchScope other) {
        return other != null && tenantId.equals(other.tenantId) && branchId.equals(other.branchId);
    }
}
