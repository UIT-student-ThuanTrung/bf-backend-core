package com.bf.kitchen.internal.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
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

    private UUID eventId;
    private UUID orderId;
    private UUID batchId;
    private UUID ticketId;
    private UUID prepAreaId;
    private Instant committedAt;
    private String orderType;
    private String queueNo;
    private UUID tableId;
    private String tableName;
    private Integer schemaVersion;
    private JsonNode parts;

    @Builder.Default
    private List<KitchenReceiveItemDto> items = new ArrayList<>();
}
