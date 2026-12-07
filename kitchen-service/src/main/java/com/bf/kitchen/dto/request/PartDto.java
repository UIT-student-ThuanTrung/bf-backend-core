package com.bf.kitchen.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record PartDto(
        UUID partId,
        UUID orderItemId,
        UUID ticketId,
        int quantity,
        Object references,
        Instant committedAt,
        UUID prepAreaId
) {}
