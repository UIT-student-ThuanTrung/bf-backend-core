package com.bf.kitchen.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record KitchenEventDto(
        @NotNull UUID eventId,
        @NotNull UUID orderId,
        @NotNull UUID batchId,
        @NotNull UUID ticketId,
        @NotNull UUID prepAreaId,
        @NotNull Instant committedAt,
        @NotNull List<PartDto> parts,
        @NotNull List<ItemDto> items,
        UUID tableId,
        String tableName,
        String orderCode, String serviceMode) {
    public KitchenEventDto(UUID eventId, UUID orderId, UUID batchId, UUID ticketId, UUID prepAreaId,
            Instant committedAt, List<PartDto> parts, List<ItemDto> items, UUID tableId, String tableName, String orderCode) {
        this(eventId, orderId, batchId, ticketId, prepAreaId, committedAt, parts, items, tableId, tableName, orderCode, null);
    }
}
