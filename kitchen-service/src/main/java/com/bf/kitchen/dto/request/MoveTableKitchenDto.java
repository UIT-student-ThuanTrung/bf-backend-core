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
        String newTableName) {}
