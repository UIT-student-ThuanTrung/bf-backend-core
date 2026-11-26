package com.bf.kitchen.dto.response;

import com.bf.kitchen.entity.enums.KitchenOrderType;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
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
public class KitchenTicketResponse {

    private UUID id;
    private UUID tenantId;
    private UUID branchId;
    private UUID orderId;
    private UUID batchId;
    private UUID prepAreaId;
    private String prepAreaName;
    private String ticketNumber;
    private String orderCode;
    private Long sequenceNo;
    private boolean fallbackPrintTriggered;
    private boolean hasUnacknowledgedAlert;
    private KitchenOrderType orderType;
    private UUID tableId;
    private String tableName;
    private String queueNo;
    private KitchenTicketStatus status;
    private Integer warningThresholdMinutes;
    private Instant receivedAt;
    private Instant startedAt;
    private Instant completedAt;
    private Instant servedAt;
    private long waitingDurationSeconds;
    private Long prepDurationSeconds;
    private boolean isOverdue;
    private Instant createdAt;

    @Builder.Default
    private List<KitchenTicketItemResponse> items = new ArrayList<>();
}
