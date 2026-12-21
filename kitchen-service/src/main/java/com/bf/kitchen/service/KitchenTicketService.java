package com.bf.kitchen.service;

import com.bf.kitchen.dto.response.KdsStationHealthResponse;
import com.bf.kitchen.dto.response.KdsStationSyncResponse;
import com.bf.kitchen.dto.response.KitchenMetricsSummary;
import com.bf.kitchen.dto.response.KitchenTicketItemResponse;
import com.bf.kitchen.dto.response.KitchenTicketResponse;
import com.bf.kitchen.dto.response.PrintTicketResponse;
import com.bf.kitchen.dto.response.UndoItemStatusResponse;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import com.bf.kitchen.internal.dto.KitchenDurableAck;
import com.bf.kitchen.internal.dto.KitchenReceiveRequest;

import java.util.List;
import java.util.UUID;

public interface KitchenTicketService {

    KitchenDurableAck receiveTicket(UUID branchId, KitchenReceiveRequest request);

    List<KitchenTicketResponse> getTickets(UUID branchId, UUID prepAreaId, List<KitchenTicketStatus> statuses);

    List<KitchenTicketResponse> getTicketsByOrderId(UUID branchId, UUID orderId);

    KdsStationSyncResponse syncStationTickets(UUID branchId, UUID prepAreaId);

    KitchenTicketResponse getTicketById(UUID branchId, UUID ticketId);

    KitchenTicketItemResponse confirmManual(UUID branchId, UUID itemId, KitchenItemStatus target, String actorName);

    KitchenTicketItemResponse transitionItemStatus(
            UUID branchId, UUID ticketItemId, KitchenItemStatus targetStatus, UUID actorId, String actorName);

    UndoItemStatusResponse undoItemStatus(UUID branchId, UUID ticketItemId, UUID actorId, String actorName);

    KitchenTicketItemResponse acknowledgeItemAlert(UUID branchId, UUID ticketItemId, UUID actorId);

    KitchenTicketItemResponse markItemServed(UUID branchId, UUID ticketItemId, UUID actorId, String actorName);

    KitchenTicketResponse markTicketServed(UUID branchId, UUID ticketId, UUID actorId, String actorName);

    PrintTicketResponse printTicket(UUID branchId, UUID ticketId, boolean isReprint);

    KdsStationHealthResponse recordStationHeartbeat(UUID branchId, UUID prepAreaId, String deviceId, String status);

    KdsStationHealthResponse getStationHealth(UUID branchId, UUID prepAreaId);

    KitchenMetricsSummary getMetricsSummary(UUID branchId);
}
