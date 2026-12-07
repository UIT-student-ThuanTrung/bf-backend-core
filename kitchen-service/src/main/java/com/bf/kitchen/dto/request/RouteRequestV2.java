package com.bf.kitchen.dto.request;

import java.util.List;
import java.util.UUID;

public record RouteRequestV2(
        int schemaVersion, UUID requestId, UUID tenantId, UUID branchId, List<RouteItemV2> items
) {}
