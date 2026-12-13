package com.bf.kitchen.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record MoveTableKitchenDto(
        @NotNull UUID eventId,
        @NotNull UUID orderId,
        UUID oldTableId,
        @NotNull UUID newTableId,
        String newTableName,
        UUID orderItemId,
        String oldTableName,
        Long revision) {
    public MoveTableKitchenDto(UUID eventId, UUID orderId, UUID oldTableId, UUID newTableId, String newTableName) {
        this(eventId, orderId, oldTableId, newTableId, newTableName, null, null, null);
    }
}
