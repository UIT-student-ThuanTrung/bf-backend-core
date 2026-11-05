package com.bf.inventory.security;

import java.util.UUID;

public record InventoryIdentity(UUID tenantId, UUID branchId, UUID userId, String role) {}
