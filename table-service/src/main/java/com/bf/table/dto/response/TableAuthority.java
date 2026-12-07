package com.bf.table.dto.response;

import java.util.UUID;

public record TableAuthority(UUID tableId, UUID tenantId, UUID branchId, boolean active, String status) {}
