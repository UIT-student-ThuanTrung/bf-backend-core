package com.bf.kitchen.mapper;

import com.bf.kitchen.dto.response.KitchenTicketItemResponse;
import com.bf.kitchen.dto.response.KitchenTicketResponse;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;

@Component
public class KitchenTicketMapper {

    private static final int UNDO_WINDOW_SECONDS = 30;

    public KitchenTicketResponse toResponse(KitchenTicket ticket) {
        if (ticket == null) {
            return null;
        }

        Instant now = Instant.now();
        Instant endInstant;
        if (ticket.getServedAt() != null) {
            endInstant = ticket.getServedAt();
        } else if (ticket.getCompletedAt() != null) {
            endInstant = ticket.getCompletedAt();
        } else if (ticket.getStatus() == KitchenTicketStatus.CANCELLED && ticket.getUpdatedAt() != null) {
            endInstant = ticket.getUpdatedAt();
        } else {
            endInstant = now;
        }

        long waitingSeconds = Duration.between(ticket.getReceivedAt(), endInstant).getSeconds();
        if (waitingSeconds < 0) {
            waitingSeconds = 0;
        }

        Long ticketPrepDuration = null;
        if (ticket.getCompletedAt() != null && ticket.getStartedAt() != null) {
            ticketPrepDuration = Duration.between(ticket.getStartedAt(), ticket.getCompletedAt()).getSeconds();
            if (ticketPrepDuration < 0) {
                ticketPrepDuration = 0L;
            }
        }

        int thresholdMinutes = ticket.getWarningThresholdMinutes() != null ? ticket.getWarningThresholdMinutes() : 15;
        boolean isOverdue = ticket.getStatus() != KitchenTicketStatus.SERVED
                && ticket.getStatus() != KitchenTicketStatus.CANCELLED
                && waitingSeconds > (thresholdMinutes * 60L);

        List<KitchenTicketItemResponse> itemResponses = (ticket.getItems() != null)
                ? ticket.getItems().stream().map(this::toItemResponse).toList()
                : Collections.emptyList();

        return KitchenTicketResponse.builder()
                .id(ticket.getId())
                .tenantId(ticket.getTenantId())
                .branchId(ticket.getBranchId())
                .orderId(ticket.getOrderId())
                .batchId(ticket.getBatchId())
                .prepAreaId(ticket.getPrepArea() != null ? ticket.getPrepArea().getId() : null)
                .prepAreaName(ticket.getPrepArea() != null ? ticket.getPrepArea().getAreaName() : null)
                .ticketNumber(ticket.getTicketNumber())
                .orderCode(ticket.getOrderCode())
                .sequenceNo(ticket.getSequenceNo())
                .fallbackPrintTriggered(ticket.isFallbackPrintTriggered())
                .hasUnacknowledgedAlert(ticket.isHasUnacknowledgedAlert())
                .orderType(ticket.getOrderType())
                .tableId(ticket.getTableId())
                .tableName(ticket.getTableName())
                .queueNo(ticket.getQueueNo())
                .status(ticket.getStatus())
                .warningThresholdMinutes(thresholdMinutes)
                .receivedAt(ticket.getReceivedAt())
                .startedAt(ticket.getStartedAt())
                .completedAt(ticket.getCompletedAt())
                .servedAt(ticket.getServedAt())
                .waitingDurationSeconds(waitingSeconds)
                .prepDurationSeconds(ticketPrepDuration)
                .isOverdue(isOverdue)
                .createdAt(ticket.getCreatedAt())
                .items(itemResponses)
                .build();
    }

    public List<KitchenTicketResponse> toResponseList(List<KitchenTicket> tickets) {
        if (tickets == null) {
            return Collections.emptyList();
        }
        return tickets.stream().map(this::toResponse).toList();
    }

    public KitchenTicketItemResponse toItemResponse(KitchenTicketItem item) {
        if (item == null) {
            return null;
        }

        Long prepDurationSeconds = null;
        if (item.getCompletedAt() != null && item.getStartedAt() != null) {
            prepDurationSeconds = Duration.between(item.getStartedAt(), item.getCompletedAt()).getSeconds();
            if (prepDurationSeconds < 0) {
                prepDurationSeconds = 0L;
            }
        }

        boolean canUndo = item.getLastStatusChangedAt() != null
                && item.getStatus() != KitchenItemStatus.QUEUED
                && item.getStatus() != KitchenItemStatus.SERVED
                && item.getStatus() != KitchenItemStatus.CANCELLED
                && Duration.between(item.getLastStatusChangedAt(), Instant.now()).getSeconds() <= UNDO_WINDOW_SECONDS;

        return KitchenTicketItemResponse.builder()
                .id(item.getId())
                .serviceMode(item.getTicket() == null ? "KDS" : item.getTicket().getServiceMode())
                .ticketId(item.getTicket() != null ? item.getTicket().getId() : null)
                .orderId(item.getOrderId())
                .orderItemId(item.getOrderItemId())
                .servingTableName(item.getServingTableName())
                .productName(item.getProductName())
                .variantId(item.getVariantId())
                .variantName(item.getVariantName())
                .quantity(item.getQuantity())
                .optionsSummary(item.getOptionsSummary())
                .optionsJson(item.getOptionsJson())
                .note(item.getNote())
                .status(item.getStatus())
                .previousStatus(item.getPreviousStatus())
                .lastStatusChangedAt(item.getLastStatusChangedAt())
                .receivedAt(item.getReceivedAt())
                .startedAt(item.getStartedAt())
                .completedAt(item.getCompletedAt())
                .servedAt(item.getServedAt())
                .cancelReason(item.getCancelReason())
                .cancelledAt(item.getCancelledAt())
                .modified(item.isModified())
                .modificationSummary(item.getModificationSummary())
                .modifiedAt(item.getModifiedAt())
                .alertAcknowledgedAt(item.getAlertAcknowledgedAt())
                .prepDurationSeconds(prepDurationSeconds)
                .canUndo(canUndo)
                .build();
    }
}
