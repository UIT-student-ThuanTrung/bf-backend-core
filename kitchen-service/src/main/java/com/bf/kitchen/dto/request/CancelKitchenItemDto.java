package com.bf.kitchen.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CancelKitchenItemDto(
        @NotNull UUID eventId,
        @NotNull UUID orderId,
        @NotNull UUID orderItemId,
        String reason) {}
