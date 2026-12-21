package com.bf.kitchen.dto.response;

import com.bf.kitchen.entity.enums.KitchenItemStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KitchenTicketItemResponse {

    private UUID id;
    private UUID ticketId;
    private String serviceMode;
    private UUID orderId;
    private UUID orderItemId;
    private String servingTableName;
    private String productName;
    private UUID variantId;
    private String variantName;
    private int quantity;
    private String optionsSummary;
    private String optionsJson;
    private String note;
    private KitchenItemStatus status;
    private KitchenItemStatus previousStatus;
    private Instant lastStatusChangedAt;
    private Instant receivedAt;
    private Instant startedAt;
    private Instant completedAt;
    private Instant servedAt;
    private String cancelReason;
    private Instant cancelledAt;
    private boolean modified;
    private String modificationSummary;
    private Instant modifiedAt;
    private Instant alertAcknowledgedAt;
    private Long prepDurationSeconds;
    private boolean canUndo;
}
