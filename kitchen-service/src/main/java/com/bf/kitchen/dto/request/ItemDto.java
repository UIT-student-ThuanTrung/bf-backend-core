package com.bf.kitchen.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ItemDto(
        UUID orderItemId,
        Object quote,
        int quantity,
        String note,
        String progress,
        Instant addedAt,
        String status,
        UUID createdBy,
        Instant createdAt
) {}
