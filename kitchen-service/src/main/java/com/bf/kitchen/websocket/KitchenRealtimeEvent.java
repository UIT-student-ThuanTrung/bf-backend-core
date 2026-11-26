package com.bf.kitchen.websocket;

import com.bf.kitchen.dto.response.KitchenTicketResponse;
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
public class KitchenRealtimeEvent {

    private String eventType;
    private UUID tenantId;
    private UUID branchId;
    private UUID orderId;
    private String orderCode;
    private UUID ticketId;
    private UUID ticketItemId;
    private UUID orderItemId;
    private UUID prepAreaId;
    private UUID productId;
    private String productCode;
    private String productName;
    private Integer quantity;
    private String status;
    private String previousStatus;
    private String orderType;
    private String tableName;
    private String queueNo;
    private Boolean isAvailable;
    private String unavailableReason;
    private String reasonDetail;
    private Instant availableAgainAt;
    private Integer affectedDraftOrdersCount;
    private UUID printJobId;
    private UUID printerId;
    private UUID fallbackPrinterId;
    private String printDocumentType;
    private String printErrorCode;
    private String cancelReason;
    private String modificationSummary;
    private boolean fallbackPrintRequired;
    private Long sequenceNo;
    private KitchenTicketResponse ticket;
    private boolean hasSoundAlert;
    private boolean callCustomer;
    private String message;
    @Builder.Default
    private Instant timestamp = Instant.now();
}
