package com.bf.kitchen.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record PreparationFacts(UUID tenantId, UUID branchId, UUID orderItemId, List<Part> parts,
        List<Completion> completions) {
    public PreparationFacts(UUID tenantId, UUID branchId, UUID orderItemId, List<Part> parts) {
        this(tenantId, branchId, orderItemId, parts, List.of());
    }

    public record Completion(UUID partId, UUID ticketId, UUID prepAreaId, int quantity, Instant doneAt) {}

    public record Part(UUID partId, String state) {}
}
