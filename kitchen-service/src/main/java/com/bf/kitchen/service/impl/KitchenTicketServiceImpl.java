package com.bf.kitchen.service.impl;

import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.dto.request.OutOfStockRequest;
import com.bf.kitchen.dto.response.KitchenTicketDetailResponse;
import com.bf.kitchen.dto.response.OutOfStockResponse;
import com.bf.kitchen.dto.response.PrintTicketResponse;
import com.bf.kitchen.entity.BranchOutOfStockProduct;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.repository.BranchOutOfStockProductRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.KitchenTicketService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class KitchenTicketServiceImpl implements KitchenTicketService {

    private final KitchenTicketRepository ticketRepository;
    private final BranchOutOfStockProductRepository outOfStockRepository;
    private final PrepAreaRepository prepAreaRepository;

    @Override
    @Transactional(readOnly = true)
    public List<KitchenTicketDetailResponse> getTickets(UUID branchId, UUID prepAreaId, String statusFilter) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        UUID effectiveBranch = branchId != null ? branchId : TenantContextHolder.getBranchId();

        List<KitchenTicket> tickets;
        if (prepAreaId != null) {
            if ("ALL".equalsIgnoreCase(statusFilter)) {
                tickets = ticketRepository.findByTenantIdAndBranchIdAndPrepAreaIdOrderByCreatedAtAsc(tenantId, effectiveBranch, prepAreaId);
            } else if (statusFilter != null && !statusFilter.isBlank()) {
                tickets = ticketRepository.findByTenantIdAndBranchIdAndPrepAreaIdAndStatusInOrderByCreatedAtAsc(
                        tenantId, effectiveBranch, prepAreaId, List.of(statusFilter.toUpperCase()));
            } else {
                // Default active tickets
                tickets = ticketRepository.findByTenantIdAndBranchIdAndPrepAreaIdAndStatusInOrderByCreatedAtAsc(
                        tenantId, effectiveBranch, prepAreaId, List.of("QUEUED", "IN_PROGRESS"));
            }
        } else {
            if ("ALL".equalsIgnoreCase(statusFilter)) {
                tickets = ticketRepository.findByTenantIdAndBranchIdOrderByCreatedAtAsc(tenantId, effectiveBranch);
            } else if (statusFilter != null && !statusFilter.isBlank()) {
                tickets = ticketRepository.findByTenantIdAndBranchIdAndStatusInOrderByCreatedAtAsc(
                        tenantId, effectiveBranch, List.of(statusFilter.toUpperCase()));
            } else {
                tickets = ticketRepository.findByTenantIdAndBranchIdAndStatusInOrderByCreatedAtAsc(
                        tenantId, effectiveBranch, List.of("QUEUED", "IN_PROGRESS"));
            }
        }

        return tickets.stream().map(this::mapToDetail).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public KitchenTicketDetailResponse getTicketById(UUID ticketId, UUID branchId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        KitchenTicket ticket = ticketRepository.findByTicketIdAndTenantId(ticketId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket not found: " + ticketId));
        return mapToDetail(ticket);
    }

    @Override
    @Transactional
    public KitchenTicketDetailResponse advanceItemProgress(UUID ticketId, UUID itemId, UUID branchId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        KitchenTicket ticket = ticketRepository.findByTicketIdAndTenantId(ticketId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket not found: " + ticketId));

        KitchenTicketItem targetItem = ticket.getItems().stream()
                .filter(i -> i.getId().equals(itemId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Item not found on ticket: " + itemId));

        String currentStatus = targetItem.getStatus();
        if ("QUEUED".equalsIgnoreCase(currentStatus)) {
            targetItem.setStatus("IN_PROGRESS");
        } else if ("IN_PROGRESS".equalsIgnoreCase(currentStatus)) {
            targetItem.setStatus("DONE");
        }

        ticket.updateStatusFromItems();
        ticketRepository.save(ticket);
        log.info("[KDS ADVANCE] Ticket {} item {} advanced from {} to {}", ticketId, itemId, currentStatus, targetItem.getStatus());
        return mapToDetail(ticket);
    }

    @Override
    @Transactional
    public KitchenTicketDetailResponse completeTicket(UUID ticketId, UUID branchId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        KitchenTicket ticket = ticketRepository.findByTicketIdAndTenantId(ticketId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket not found: " + ticketId));

        for (KitchenTicketItem item : ticket.getItems()) {
            if (!"CANCELLED".equalsIgnoreCase(item.getStatus())) {
                item.setStatus("DONE");
            }
        }
        ticket.setStatus("DONE");
        ticketRepository.save(ticket);
        log.info("[KDS COMPLETE] Ticket {} marked DONE", ticketId);
        return mapToDetail(ticket);
    }

    @Override
    @Transactional
    public PrintTicketResponse printTicket(UUID ticketId, UUID branchId, boolean isReprint) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        KitchenTicket ticket = ticketRepository.findByTicketIdAndTenantId(ticketId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket not found: " + ticketId));

        Instant now = Instant.now();
        ticket.setPrintedAt(now);
        ticketRepository.save(ticket);

        String prepAreaName = prepAreaRepository.findById(ticket.getPrepAreaId())
                .map(PrepArea::getAreaName)
                .orElse("KHU CHẾ BIẾN");

        StringBuilder sb = new StringBuilder();
        sb.append("================================\n");
        sb.append("        PHIẾU CHẾ BIẾN\n");
        sb.append("       ").append(prepAreaName.toUpperCase()).append("\n");
        if (isReprint) {
            sb.append("     *** BẢN IN LẠI ***\n");
        }
        sb.append("================================\n");
        sb.append("Số đơn: ").append(ticket.getQueueNo() != null ? ticket.getQueueNo() : ticket.getOrderId().toString().substring(0, 8)).append("\n");
        sb.append("Loại đơn: ").append(ticket.getOrderType()).append("\n");
        sb.append("Thời gian: ").append(DateTimeFormatter.ISO_INSTANT.format(now)).append("\n");
        sb.append("--------------------------------\n");
        sb.append(String.format("%-4s %-20s\n", "SL", "TÊN MÓN"));
        sb.append("--------------------------------\n");

        for (KitchenTicketItem item : ticket.getItems()) {
            String name = item.getItemName() != null ? item.getItemName() : "Món";
            sb.append(String.format("%-4d %-20s\n", item.getQuantity(), name));
            if (item.getNote() != null && !item.getNote().isBlank()) {
                sb.append("   * Ghi chú: ").append(item.getNote()).append("\n");
            }
        }
        sb.append("================================\n\n\n");

        // Basic ESC/POS sequence (Init + Text + Cut)
        byte[] escInit = new byte[]{0x1B, 0x40};
        byte[] contentBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] escCut = new byte[]{0x1D, 0x56, 0x41, 0x00};
        byte[] fullEscPos = new byte[escInit.length + contentBytes.length + escCut.length];
        System.arraycopy(escInit, 0, fullEscPos, 0, escInit.length);
        System.arraycopy(contentBytes, 0, fullEscPos, escInit.length, contentBytes.length);
        System.arraycopy(escCut, 0, fullEscPos, escInit.length + contentBytes.length, escCut.length);

        return PrintTicketResponse.builder()
                .ticketId(ticket.getTicketId())
                .orderId(ticket.getOrderId())
                .prepAreaName(prepAreaName)
                .orderType(ticket.getOrderType())
                .queueNo(ticket.getQueueNo())
                .isReprint(isReprint)
                .printedAt(now)
                .printContent(sb.toString())
                .escPosBase64(Base64.getEncoder().encodeToString(fullEscPos))
                .build();
    }

    @Override
    @Transactional
    public OutOfStockResponse reportOutOfStock(OutOfStockRequest request, UUID branchId, UUID userId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        UUID effectiveBranch = branchId != null ? branchId : TenantContextHolder.getBranchId();

        BranchOutOfStockProduct record = BranchOutOfStockProduct.builder()
                .tenantId(tenantId)
                .branchId(effectiveBranch)
                .productId(request.getProductId())
                .productName(request.getProductName())
                .reason(request.getReason())
                .reportedBy(userId)
                .createdAt(Instant.now())
                .build();

        outOfStockRepository.save(record);
        log.warn("[KDS OUT OF STOCK] Product {} marked out-of-stock for branch {}", request.getProductId(), effectiveBranch);

        return OutOfStockResponse.builder()
                .productId(record.getProductId())
                .productName(record.getProductName())
                .reason(record.getReason())
                .reportedBy(record.getReportedBy())
                .createdAt(record.getCreatedAt())
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OutOfStockResponse> getOutOfStockProducts(UUID branchId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        UUID effectiveBranch = branchId != null ? branchId : TenantContextHolder.getBranchId();

        return outOfStockRepository.findByTenantIdAndBranchId(tenantId, effectiveBranch)
                .stream()
                .map(r -> OutOfStockResponse.builder()
                        .productId(r.getProductId())
                        .productName(r.getProductName())
                        .reason(r.getReason())
                        .reportedBy(r.getReportedBy())
                        .createdAt(r.getCreatedAt())
                        .build())
                .toList();
    }

    @Override
    @Transactional
    public void restoreOutOfStock(UUID productId, UUID branchId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        UUID effectiveBranch = branchId != null ? branchId : TenantContextHolder.getBranchId();
        outOfStockRepository.deleteByTenantIdAndBranchIdAndProductId(tenantId, effectiveBranch, productId);
        log.info("[KDS IN STOCK] Product {} restored to active for branch {}", productId, effectiveBranch);
    }

    private KitchenTicketDetailResponse mapToDetail(KitchenTicket ticket) {
        long elapsed = ticket.getCreatedAt() != null
                ? Duration.between(ticket.getCreatedAt(), Instant.now()).toMinutes()
                : 0;

        List<KitchenTicketDetailResponse.ItemDto> itemDtos = ticket.getItems().stream()
                .map(i -> KitchenTicketDetailResponse.ItemDto.builder()
                        .id(i.getId())
                        .partId(i.getPartId())
                        .orderItemId(i.getOrderItemId())
                        .quantity(i.getQuantity())
                        .itemName(i.getItemName())
                        .status(i.getStatus())
                        .note(i.getNote())
                        .createdAt(i.getCreatedAt())
                        .build())
                .toList();

        return KitchenTicketDetailResponse.builder()
                .ticketId(ticket.getTicketId())
                .orderId(ticket.getOrderId())
                .batchId(ticket.getBatchId())
                .prepAreaId(ticket.getPrepAreaId())
                .orderType(ticket.getOrderType())
                .queueNo(ticket.getQueueNo())
                .businessDate(ticket.getBusinessDate())
                .status(ticket.getStatus())
                .createdAt(ticket.getCreatedAt())
                .updatedAt(ticket.getUpdatedAt())
                .printedAt(ticket.getPrintedAt())
                .elapsedMinutes(elapsed)
                .items(itemDtos)
                .build();
    }
}
