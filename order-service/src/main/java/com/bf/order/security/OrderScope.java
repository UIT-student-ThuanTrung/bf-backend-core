package com.bf.order.security;

import java.util.Objects;
import java.util.UUID;

/** Trusted, immutable identity. Construct only from an authenticated request or stored job authority. */
public record OrderScope(UUID tenantId, UUID branchId, UUID userId, Role role) {
    public enum Role { OWNER, MANAGER, CASHIER, WAITER, KITCHEN, STOREKEEPER }

    public OrderScope {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(branchId, "branchId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(role, "role");
    }

    public TenantBranchScope tenantBranch() {
        return new TenantBranchScope(tenantId, branchId);
    }

    public boolean sameBranch(OrderScope other) {
        return other != null && tenantId.equals(other.tenantId) && branchId.equals(other.branchId);
    }

    public static UUID uuid(String value) {
        UUID id = UUID.fromString(Objects.requireNonNull(value));
        if (!id.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException("Noncanonical UUID");
        return id;
    }
}
