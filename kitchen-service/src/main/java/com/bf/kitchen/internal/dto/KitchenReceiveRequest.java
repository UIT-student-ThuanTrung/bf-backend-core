package com.bf.kitchen.internal.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class KitchenReceiveRequest {

    @NotNull(message = "eventId is required")
    private UUID eventId;

    @NotNull(message = "orderId is required")
    private UUID orderId;

    private UUID batchId;

    @NotNull(message = "ticketId is required")
    private UUID ticketId;

    private UUID prepAreaId;
    private Instant committedAt;
    private String orderType;
    private String queueNo;
    private UUID tableId;
    private String tableName;
    private Integer schemaVersion;
    private JsonNode parts;

    @NotEmpty(message = "Ticket must contain at least one item")
    @Builder.Default
    private List<@Valid KitchenReceiveItemDto> items = new ArrayList<>();
}
