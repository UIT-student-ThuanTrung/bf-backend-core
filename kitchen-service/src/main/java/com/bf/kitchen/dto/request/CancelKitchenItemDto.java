package com.bf.kitchen.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CancelKitchenItemDto(
        @NotNull UUID eventId,
        @NotNull UUID orderId,
        @NotNull UUID orderItemId,
        String reason,
        Set<@NotNull UUID> expectedPartIds,
        Map<@NotNull UUID, @NotNull String> expectedPartStates) {
    public CancelKitchenItemDto {
        expectedPartIds = expectedPartIds == null ? Set.of() : expectedPartIds;
    }

    public CancelKitchenItemDto(UUID eventId, UUID orderId, UUID orderItemId, String reason, Set<UUID> parts) {
        this(eventId, orderId, orderItemId, reason, parts, null);
    }

    public CancelKitchenItemDto(UUID eventId, UUID orderId, UUID orderItemId, String reason) {
        this(eventId, orderId, orderItemId, reason, Set.of());
    }
}
