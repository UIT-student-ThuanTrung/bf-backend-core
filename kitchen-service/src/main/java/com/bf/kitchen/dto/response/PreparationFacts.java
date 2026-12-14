package com.bf.kitchen.dto.response;

import java.util.List;
import java.util.UUID;

public record PreparationFacts(UUID tenantId, UUID branchId, UUID orderItemId, List<Part> parts) {
    public record Part(UUID partId, String state) {}
}
