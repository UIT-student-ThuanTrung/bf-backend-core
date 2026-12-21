package com.bf.kitchen.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record TakeawayKitchenEventDto(
        int schemaVersion,
        @NotNull UUID eventId,
        @NotNull UUID orderId,
        @NotNull UUID batchId,
        @NotNull UUID ticketId,
        @NotNull UUID prepAreaId,
        @NotNull Instant committedAt,
        @NotNull List<PartDto> parts,
        @NotNull List<ItemDto> items,
        String orderType,
        String queueNo,
        LocalDate businessDate,
        String orderCode, String serviceMode) {
}
