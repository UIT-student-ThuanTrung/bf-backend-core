package com.bf.kitchen.service;

import com.bf.kitchen.dto.request.OutOfStockRequest;
import com.bf.kitchen.dto.response.KitchenTicketDetailResponse;
import com.bf.kitchen.dto.response.OutOfStockResponse;
import com.bf.kitchen.dto.response.PrintTicketResponse;

import java.util.List;
import java.util.UUID;

public interface KitchenTicketService {
    List<KitchenTicketDetailResponse> getTickets(UUID branchId, UUID prepAreaId, String statusFilter);
    KitchenTicketDetailResponse getTicketById(UUID ticketId, UUID branchId);
    KitchenTicketDetailResponse advanceItemProgress(UUID ticketId, UUID itemId, UUID branchId);
    KitchenTicketDetailResponse completeTicket(UUID ticketId, UUID branchId);
    PrintTicketResponse printTicket(UUID ticketId, UUID branchId, boolean isReprint);
    OutOfStockResponse reportOutOfStock(OutOfStockRequest request, UUID branchId, UUID userId);
    List<OutOfStockResponse> getOutOfStockProducts(UUID branchId);
    void restoreOutOfStock(UUID productId, UUID branchId);
}
