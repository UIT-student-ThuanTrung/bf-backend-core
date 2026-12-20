package com.bf.kitchen.dto.response;

import java.util.UUID;

public record KdsScreen(UUID id, UUID tenantId, UUID branchId, String displayName) {}
