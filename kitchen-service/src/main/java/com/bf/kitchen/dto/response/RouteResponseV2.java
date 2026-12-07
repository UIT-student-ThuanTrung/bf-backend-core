package com.bf.kitchen.dto.response;

import java.util.List;
import java.util.UUID;

public record RouteResponseV2(
        int schemaVersion, UUID requestId, UUID tenantId, UUID branchId, List<RouteResultV2> items
) {}
