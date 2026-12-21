package com.bf.kitchen.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ForbiddenException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.dto.response.KdsStationHealthResponse;
import com.bf.kitchen.dto.response.KdsStationSyncResponse;
import com.bf.kitchen.dto.response.KitchenMetricsSummary;
import com.bf.kitchen.dto.response.KitchenTicketItemResponse;
import com.bf.kitchen.dto.response.KitchenTicketResponse;
import com.bf.kitchen.dto.response.PrintTicketResponse;
import com.bf.kitchen.dto.response.UndoItemStatusResponse;
import com.bf.kitchen.entity.KitchenStatusHistory;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenOrderType;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import com.bf.kitchen.internal.dto.KitchenDurableAck;
import com.bf.kitchen.internal.dto.KitchenReceiveItemDto;
import com.bf.kitchen.internal.dto.KitchenReceiveRequest;
import com.bf.kitchen.mapper.KitchenTicketMapper;
import com.bf.kitchen.repository.KitchenStatusHistoryRepository;
import com.bf.kitchen.repository.KitchenTicketItemRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.repository.StaffPrepAreaAssignmentRepository;
import com.bf.kitchen.service.KdsStationHealthService;
import com.bf.kitchen.security.KitchenScopeGuard;
import com.bf.kitchen.service.KitchenTicketService;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class KitchenTicketServiceImpl implements KitchenTicketService {

    private static final int UNDO_WINDOW_SECONDS = 30;
    private static final UUID SYSTEM_ACTOR_ID = UUID.fromString("00000000-0000-0000-0000-000000000000");

    private final KitchenScopeGuard scopeGuard;
    private final KitchenTicketRepository kitchenTicketRepository;
    private final KitchenTicketItemRepository kitchenTicketItemRepository;
    private final KitchenStatusHistoryRepository kitchenStatusHistoryRepository;
    private final PrepAreaRepository prepAreaRepository;
    private final StaffPrepAreaAssignmentRepository staffPrepAreaAssignmentRepository;
    private final KdsStationHealthService stationHealthService;
    private final KitchenTicketMapper kitchenTicketMapper;
    private final KitchenEventPublisher eventPublisher;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    @Transactional
    public KitchenDurableAck receiveTicket(UUID branchId, KitchenReceiveRequest request) {
        if (request == null || request.getEventId() == null || request.getTicketId() == null || request.getOrderId() == null) {
            throw new BadRequestException("Invalid ticket ingestion request: eventId, ticketId, and orderId are required");
        }
        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new BadRequestException("Ticket must contain at least one item");
        }

        UUID tenantId = TenantContextHolder.getTenantId();

        // 1. Idempotency Check: if eventId has already been processed, return durable ACK immediately
        Optional<KitchenTicket> existing = kitchenTicketRepository.findByBranchIdAndEventId(branchId, request.getEventId());
        if (existing.isPresent()) {
            log.info("[KITCHEN INGESTION] Ticket already ingested for eventId: {}, returning durable ACK", request.getEventId());
            return new KitchenDurableAck(request.getEventId(), true);
        }

        // 2. Resolve target PrepArea
        PrepArea prepArea = null;
        if (request.getPrepAreaId() != null) {
            prepArea = prepAreaRepository.findByIdAndBranchId(request.getPrepAreaId(), branchId).orElse(null);
        }
        if (prepArea == null) {
            prepArea = prepAreaRepository.findByBranchIdAndIsDefaultTrueAndIsActiveTrue(branchId)
                    .orElseThrow(() -> new ResourceNotFoundException("No valid or default prep area found for branch: " + branchId));
        }

        if (tenantId == null) {
            tenantId = prepArea.getTenantId();
        }

        // 3. Resolve Order Type and format Ticket Number
        KitchenOrderType orderType = KitchenOrderType.DINE_IN;
        if (request.getOrderType() != null && !request.getOrderType().isBlank()) {
            if ("TAKEAWAY".equalsIgnoreCase(request.getOrderType())) {
                orderType = KitchenOrderType.TAKEAWAY;
            } else if ("DINE_IN".equalsIgnoreCase(request.getOrderType())) {
                orderType = KitchenOrderType.DINE_IN;
            } else {
                throw new BadRequestException("Unsupported order type: " + request.getOrderType());
            }
        }

        String shortId = request.getTicketId().toString().substring(0, 6).toUpperCase();
        String ticketNumber = (orderType == KitchenOrderType.TAKEAWAY && request.getQueueNo() != null)
                ? "#M-" + request.getQueueNo()
                : "#B-" + shortId;

        Instant now = Instant.now();
        Instant receivedAt = request.getCommittedAt() != null ? request.getCommittedAt() : now;
        UUID batchId = request.getBatchId() != null ? request.getBatchId() : request.getOrderId();
        boolean kdsOnline = stationHealthService.isStationOnline(tenantId, branchId, prepArea.getId());
        boolean triggerFallbackPrint = !kdsOnline;

        KitchenTicket ticket = KitchenTicket.builder()
                .id(request.getTicketId())
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(request.getOrderId())
                .orderCode("ORD-" + request.getOrderId().toString().substring(0, 8).toUpperCase())
                .batchId(batchId)
                .prepArea(prepArea)
                .eventId(request.getEventId())
                .ticketNumber(ticketNumber)
                .orderType(orderType)
                .tableId(request.getTableId())
                .tableName(request.getTableName())
                .queueNo(request.getQueueNo())
                .status(KitchenTicketStatus.QUEUED)
                .warningThresholdMinutes(15)
                .sequenceNo(System.currentTimeMillis())
                .fallbackPrintTriggered(triggerFallbackPrint)
                .receivedAt(receivedAt)
                .build();

        // 4. Build ticket items strictly
        List<KitchenTicketItem> items = new ArrayList<>();
        for (KitchenReceiveItemDto itemDto : request.getItems()) {
            if (itemDto.getOrderItemId() == null) {
                throw new BadRequestException("Item orderItemId is required");
            }
            if (itemDto.getQuantity() < 1) {
                throw new BadRequestException("Item quantity must be at least 1 for orderItemId: " + itemDto.getOrderItemId());
            }

            String optionsJson = null;
            if (itemDto.getOptions() != null) {
                try {
                    optionsJson = objectMapper.writeValueAsString(itemDto.getOptions());
                } catch (Exception ex) {
                    log.warn("Failed to serialize options to JSON for item {}: {}", itemDto.getOrderItemId(), ex.getMessage());
                }
            } else if (itemDto.getQuote() != null && itemDto.getQuote().has("options")) {
                try {
                    optionsJson = objectMapper.writeValueAsString(itemDto.getQuote().get("options"));
                } catch (Exception ex) {
                    log.warn("Failed to serialize quote options to JSON for item {}: {}", itemDto.getOrderItemId(), ex.getMessage());
                }
            }

            // Strictly resolve variantId: check variantId first, then quote.variantId.
            // Never fallback to productId and never generate random UUIDs.
            UUID variantId = itemDto.getVariantId();
            if (variantId == null && itemDto.getQuote() != null && itemDto.getQuote().has("variantId")) {
                try {
                    variantId = UUID.fromString(itemDto.getQuote().get("variantId").asText());
                } catch (Exception ex) {
                    log.warn("Failed to parse variantId UUID from quote for item {}: {}", itemDto.getOrderItemId(), ex.getMessage());
                }
            }
            if (variantId == null) {
                throw new BadRequestException("Valid variantId is required for item orderItemId: " + itemDto.getOrderItemId());
            }

            String optionsSummary = itemDto.getOptionsSummary();
            if (optionsSummary == null && itemDto.getOptions() != null && itemDto.getOptions().isTextual()) {
                optionsSummary = itemDto.getOptions().asText();
            }

            String displayProductName = itemDto.getProductName();
            if (displayProductName == null || displayProductName.isBlank()) {
                throw new BadRequestException("Product name is required for item orderItemId: " + itemDto.getOrderItemId());
            }

            KitchenTicketItem item = KitchenTicketItem.builder()
                    .ticket(ticket)
                    .tenantId(tenantId)
                    .branchId(branchId)
                    .orderId(request.getOrderId())
                    .orderItemId(itemDto.getOrderItemId())
                    .productName(displayProductName)
                    .variantId(variantId)
                    .variantName(itemDto.getVariantName())
                    .quantity(itemDto.getQuantity())
                    .optionsSummary(optionsSummary)
                    .optionsJson(optionsJson)
                    .note(itemDto.getNote())
                    .status(KitchenItemStatus.QUEUED)
                    .receivedAt(receivedAt)
                    .build();
            items.add(item);
        }
        ticket.setItems(items);

        KitchenTicket savedTicket = kitchenTicketRepository.save(ticket);
        log.info("[KITCHEN INGESTION] Saved ticket {} with {} item(s) for branch {}",
                savedTicket.getTicketNumber(), items.size(), branchId);

        // 5. Broadcast real-time WebSocket event for KDS and Web POS (kèm full ticket snapshot cho NFR-01)
        KitchenTicketResponse ticketSnapshot = kitchenTicketMapper.toResponse(savedTicket);
        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                .eventType("NEW_TICKET")
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(savedTicket.getOrderId())
                .orderCode(savedTicket.getOrderCode())
                .ticketId(savedTicket.getId())
                .prepAreaId(prepArea.getId())
                .orderType(savedTicket.getOrderType().name())
                .tableName(savedTicket.getTableName())
                .queueNo(savedTicket.getQueueNo())
                .status(savedTicket.getStatus().name())
                .sequenceNo(savedTicket.getSequenceNo())
                .fallbackPrintRequired(triggerFallbackPrint)
                .ticket(ticketSnapshot)
                .hasSoundAlert(true)
                .callCustomer(false)
                .message("Phiếu chế biến mới " + savedTicket.getTicketNumber() + " vừa được gửi đến " + prepArea.getAreaName() + "!")
                .build());

        if (triggerFallbackPrint) {
            eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                    .eventType("KDS_FALLBACK_PRINT_REQUIRED")
                    .tenantId(tenantId)
                    .branchId(branchId)
                    .orderId(savedTicket.getOrderId())
                    .orderCode(savedTicket.getOrderCode())
                    .ticketId(savedTicket.getId())
                    .prepAreaId(prepArea.getId())
                    .orderType(savedTicket.getOrderType().name())
                    .tableName(savedTicket.getTableName())
                    .queueNo(savedTicket.getQueueNo())
                    .fallbackPrintRequired(true)
                    .ticket(ticketSnapshot)
                    .hasSoundAlert(true)
                    .message("KDS khu vực " + prepArea.getAreaName() + " đang offline — cần in phiếu dự phòng!")
                    .build());
        }

        return new KitchenDurableAck(request.getEventId(), true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<KitchenTicketResponse> getTickets(UUID branchId, UUID prepAreaId, List<KitchenTicketStatus> statuses) {
        List<KitchenTicket> scoped;
        if (scopeGuard.restrictedToAssignedStations(branchId)) {
            Set<UUID> stationIds = scopeGuard.stations(branchId, prepAreaId);
            if (stationIds.isEmpty()) {
                return List.of();
            }
            scoped = kitchenTicketRepository.findByTenantIdAndBranchIdAndPrepAreaIdInOrderByReceivedAtAsc(
                    TenantContextHolder.requireTenantId(), branchId, stationIds);
        } else {
            if (prepAreaId != null) {
                scopeGuard.station(branchId, prepAreaRepository.findByIdAndBranchId(prepAreaId, branchId)
                        .orElseThrow(() -> new ResourceNotFoundException("Preparation area not found")));
            }
            scoped = kitchenTicketRepository.findScopedTickets(TenantContextHolder.requireTenantId(), branchId, prepAreaId);
        }
        List<KitchenTicket> tickets = scoped.stream()
                .filter(t -> statuses == null || statuses.isEmpty() || statuses.contains(t.getStatus())).toList();
        return kitchenTicketMapper.toResponseList(tickets);
    }

    @Override
    @Transactional(readOnly = true)
    public List<KitchenTicketResponse> getTicketsByOrderId(UUID branchId, UUID orderId) {
        List<KitchenTicket> tickets = kitchenTicketRepository.findByBranchIdAndOrderIdOrderByReceivedAtAsc(branchId, orderId);
        return kitchenTicketMapper.toResponseList(tickets);
    }

    @Override
    @Transactional(readOnly = true)
    public KdsStationSyncResponse syncStationTickets(UUID branchId, UUID prepAreaId) {
        PrepArea prepArea = prepAreaRepository.findByIdAndBranchId(prepAreaId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found: " + prepAreaId));

        UUID kitchenOnlyUserId = resolveRestrictedKitchenStaffId();
        if (kitchenOnlyUserId != null) {
            boolean assigned = staffPrepAreaAssignmentRepository
                    .existsByBranchIdAndUserIdAndPrepAreaId(branchId, kitchenOnlyUserId, prepAreaId);
            if (!assigned) {
                throw new ForbiddenException("Nhân viên bếp/bar không được phân công vào khu vực chế biến này (QĐ-11)");
            }
        }

        List<KitchenTicketStatus> activeStatuses = List.of(
                KitchenTicketStatus.QUEUED,
                KitchenTicketStatus.IN_PROGRESS,
                KitchenTicketStatus.READY
        );
        List<KitchenTicket> activeTickets = kitchenTicketRepository
                .findActiveForStationSync(branchId, prepAreaId, activeStatuses);
        List<KitchenTicketResponse> mapped = kitchenTicketMapper.toResponseList(activeTickets);

        Long latestSeq = activeTickets.stream()
                .map(KitchenTicket::getSequenceNo)
                .filter(Objects::nonNull)
                .max(Long::compareTo)
                .orElse(0L);

        UUID tenantId = TenantContextHolder.getTenantId() != null ? TenantContextHolder.getTenantId() : prepArea.getTenantId();
        boolean online = stationHealthService.isStationOnline(tenantId, branchId, prepAreaId);

        return KdsStationSyncResponse.builder()
                .prepAreaId(prepArea.getId())
                .prepAreaName(prepArea.getAreaName())
                .kdsOnline(online)
                .serverTimestamp(Instant.now())
                .latestSequenceNo(latestSeq)
                .totalActiveTickets(mapped.size())
                .activeTickets(mapped)
                .build();
    }

    @Override
    @Transactional
    public KitchenTicketItemResponse acknowledgeItemAlert(UUID branchId, UUID ticketItemId, UUID actorId) {
        KitchenTicketItem item = kitchenTicketItemRepository.findByIdAndBranchId(ticketItemId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket item not found: " + ticketItemId));

        Instant now = Instant.now();
        item.setAlertAcknowledgedAt(now);
        item.setAlertAcknowledgedBy(actorId != null ? actorId : SYSTEM_ACTOR_ID);
        KitchenTicketItem savedItem = kitchenTicketItemRepository.save(item);

        KitchenTicket ticket = item.getTicket();
        List<KitchenTicketItem> siblings = kitchenTicketItemRepository.findByBranchIdAndTicketId(branchId, ticket.getId());
        boolean stillHasUnacked = siblings.stream().anyMatch(s ->
                (s.getStatus() == KitchenItemStatus.CANCELLED || s.isModified())
                        && s.getAlertAcknowledgedAt() == null);
        ticket.setHasUnacknowledgedAlert(stillHasUnacked);
        kitchenTicketRepository.save(ticket);

        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                .eventType("ALERT_ACKNOWLEDGED")
                .tenantId(item.getTenantId())
                .branchId(branchId)
                .orderId(ticket.getOrderId())
                .orderCode(ticket.getOrderCode())
                .ticketId(ticket.getId())
                .ticketItemId(savedItem.getId())
                .orderItemId(savedItem.getOrderItemId())
                .prepAreaId(ticket.getPrepAreaId())
                .productName(savedItem.getProductName())
                .status(savedItem.getStatus().name())
                .hasSoundAlert(false)
                .message("Đã xác nhận cảnh báo món " + savedItem.getProductName())
                .build());

        return kitchenTicketMapper.toItemResponse(savedItem);
    }

    @Override
    @Transactional(readOnly = true)
    public KdsStationHealthResponse recordStationHeartbeat(UUID branchId, UUID prepAreaId, String deviceId, String status) {
        PrepArea prepArea = prepAreaRepository.findByIdAndBranchId(prepAreaId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found: " + prepAreaId));
        UUID tenantId = TenantContextHolder.getTenantId() != null ? TenantContextHolder.getTenantId() : prepArea.getTenantId();
        Instant heartbeatAt = stationHealthService.recordHeartbeat(tenantId, branchId, prepAreaId, deviceId, status);
        int activeCount = stationHealthService.countActiveDevices(tenantId, branchId, prepAreaId);
        boolean online = activeCount > 0;
        return KdsStationHealthResponse.builder()
                .prepAreaId(prepArea.getId())
                .prepAreaName(prepArea.getAreaName())
                .online(online)
                .activeDeviceCount(activeCount)
                .lastHeartbeatAt(heartbeatAt)
                .fallbackPrintRecommended(!online)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public KdsStationHealthResponse getStationHealth(UUID branchId, UUID prepAreaId) {
        PrepArea prepArea = prepAreaRepository.findByIdAndBranchId(prepAreaId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found: " + prepAreaId));
        UUID tenantId = TenantContextHolder.getTenantId() != null ? TenantContextHolder.getTenantId() : prepArea.getTenantId();
        int activeCount = stationHealthService.countActiveDevices(tenantId, branchId, prepAreaId);
        boolean online = activeCount > 0;
        return KdsStationHealthResponse.builder()
                .prepAreaId(prepArea.getId())
                .prepAreaName(prepArea.getAreaName())
                .online(online)
                .activeDeviceCount(activeCount)
                .lastHeartbeatAt(stationHealthService.getLastHeartbeatAt(tenantId, branchId, prepAreaId))
                .fallbackPrintRecommended(!online)
                .build();
    }

    private UUID resolveRestrictedKitchenStaffId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null || auth.getAuthorities() == null) {
            return null;
        }
        boolean hasBroadAccess = auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(r -> r.equals("ROLE_OWNER") || r.equals("OWNER")
                        || r.equals("ROLE_MANAGER") || r.equals("MANAGER")
                        || r.equals("ROLE_CASHIER") || r.equals("CASHIER")
                        || r.equals("ROLE_WAITER") || r.equals("WAITER")
                        || r.equals("ROLE_ADMIN"));
        if (hasBroadAccess) {
            return null;
        }
        boolean isKitchen = auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(r -> r.equals("ROLE_KITCHEN") || r.equals("KITCHEN"));
        if (!isKitchen) {
            return null;
        }
        try {
            return UUID.fromString(auth.getName());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public KitchenTicketResponse getTicketById(UUID branchId, UUID ticketId) {
        scopeGuard.actor(branchId, "OWNER", "MANAGER", "KITCHEN", "CASHIER", "WAITER");
        KitchenTicket ticket = kitchenTicketRepository.findByIdAndTenantIdAndBranchId(ticketId,
                TenantContextHolder.requireTenantId(), branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket not found: " + ticketId));
        scopeGuard.ticket(branchId, ticket);
        return kitchenTicketMapper.toResponse(ticket);
    }

    @Override
    @Transactional
    public KitchenTicketItemResponse confirmManual(
            UUID branchId, UUID itemId, KitchenItemStatus target, String actorName) {
        UUID actor = scopeGuard.actor(branchId, "CASHIER", "WAITER");
        if (target != KitchenItemStatus.DONE && target != KitchenItemStatus.SERVED) {
            throw new BadRequestException("Chỉ được xác nhận đã xong hoặc đã phục vụ");
        }
        var item = kitchenTicketItemRepository.findByIdAndTenantIdAndBranchId(
                        itemId, TenantContextHolder.requireTenantId(), branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy món"));
        scopeGuard.item(branchId, item);
        if (!List.of("MANUAL", "PRINTER").contains(item.getTicket().getServiceMode())) {
            throw new BadRequestException("Phiếu này do màn hình bếp xử lý");
        }
        if (item.getStatus() == target) {
            return kitchenTicketMapper.toItemResponse(item);
        }
        if (item.getStatus() != KitchenItemStatus.QUEUED && item.getStatus() != KitchenItemStatus.IN_PROGRESS
                && item.getStatus() != KitchenItemStatus.DONE) {
            throw new BadRequestException("Món đã phục vụ hoặc đã hủy");
        }
        if (target == KitchenItemStatus.SERVED) {
            return serve(branchId, item, actor, actorName);
        }
        return transition(branchId, item, target, actor, actorName);
    }

    @Override
    @Transactional
    public KitchenTicketItemResponse transitionItemStatus(
            UUID branchId, UUID ticketItemId, KitchenItemStatus targetStatus, UUID actorId, String actorName) {
        actorId = scopeGuard.actor(branchId, "OWNER", "MANAGER", "KITCHEN");

        KitchenTicketItem item = kitchenTicketItemRepository.findByIdAndTenantIdAndBranchId(ticketItemId,
                TenantContextHolder.requireTenantId(), branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket item not found: " + ticketItemId));
        scopeGuard.item(branchId, item);

        if (!"KDS".equals(item.getTicket().getServiceMode())) {
            throw new BadRequestException("Phiếu này được xác nhận trên POS");
        }
        return transition(branchId, item, targetStatus, actorId, actorName);
    }

    private KitchenTicketItemResponse transition(UUID branchId, KitchenTicketItem item,
            KitchenItemStatus targetStatus, UUID actorId, String actorName) {
        KitchenItemStatus currentStatus = item.getStatus();
        if (currentStatus == KitchenItemStatus.SERVED || currentStatus == KitchenItemStatus.CANCELLED) {
            throw new BadRequestException("Cannot update status of item that is already " + currentStatus);
        }

        KitchenItemStatus nextStatus;

        // One-touch progression determination - thực hiện cho các món ăn làm sẵn chỉ cần lấy ra và phục vụ
        if (targetStatus != null) {
            nextStatus = targetStatus;
        } else {
            // Automatic 1-touch jump: QUEUED -> IN_PROGRESS -> DONE
            if (currentStatus == KitchenItemStatus.QUEUED) {
                nextStatus = KitchenItemStatus.IN_PROGRESS;
            } else if (currentStatus == KitchenItemStatus.IN_PROGRESS) {
                nextStatus = KitchenItemStatus.DONE;
            } else {
                throw new BadRequestException("Item is already in status " + currentStatus + " and cannot auto-progress");
            }
        }

        if (currentStatus == nextStatus) {
            return kitchenTicketMapper.toItemResponse(item);
        }

        Instant now = Instant.now();
        item.setPreviousStatus(currentStatus);
        item.setStatus(nextStatus);
        item.setLastStatusChangedAt(now);

        if (nextStatus == KitchenItemStatus.IN_PROGRESS && item.getStartedAt() == null) {
            item.setStartedAt(now);
        } else if (nextStatus == KitchenItemStatus.DONE) {
            if (item.getStartedAt() == null) {
                item.setStartedAt(now);
            }
            item.setCompletedAt(now);
        }

        KitchenTicketItem savedItem = kitchenTicketItemRepository.save(item);

        // Record status change history
        KitchenStatusHistory history = KitchenStatusHistory.builder()
                .tenantId(item.getTenantId())
                .branchId(branchId)
                .ticketItem(savedItem)
                .fromStatus(currentStatus)
                .toStatus(nextStatus)
                .actorId(actorId != null ? actorId : SYSTEM_ACTOR_ID)
                .actorName(actorName != null ? actorName : "Kitchen Staff")
                .isUndo(false)
                .build();
        kitchenStatusHistoryRepository.save(history);

        // Evaluate overall ticket status
        KitchenTicket ticket = item.getTicket();
        List<KitchenTicketItem> siblingItems = kitchenTicketItemRepository.findByTenantIdAndBranchIdAndTicketId(
                TenantContextHolder.requireTenantId(), branchId, ticket.getId());

        boolean allItemsDone = siblingItems.stream().allMatch(sib ->
                sib.getStatus() == KitchenItemStatus.DONE
                || sib.getStatus() == KitchenItemStatus.SERVED
                || sib.getStatus() == KitchenItemStatus.CANCELLED);

        boolean hasStarted = siblingItems.stream().anyMatch(sib ->
                sib.getStatus() == KitchenItemStatus.IN_PROGRESS
                || sib.getStatus() == KitchenItemStatus.DONE
                || sib.getStatus() == KitchenItemStatus.SERVED);

        boolean ticketReady = false;
        if (allItemsDone && ticket.getStatus() != KitchenTicketStatus.READY && ticket.getStatus() != KitchenTicketStatus.SERVED) {
            ticket.setStatus(KitchenTicketStatus.READY);
            if (ticket.getStartedAt() == null) {
                ticket.setStartedAt(now);
            }
            ticket.setCompletedAt(now);
            kitchenTicketRepository.save(ticket);
            ticketReady = true;
        } else if (hasStarted && ticket.getStatus() == KitchenTicketStatus.QUEUED) {
            ticket.setStatus(KitchenTicketStatus.IN_PROGRESS);
            if (ticket.getStartedAt() == null) {
                ticket.setStartedAt(now);
            }
            kitchenTicketRepository.save(ticket);
        }

        // Publish WebSocket Events
        boolean isDone = (nextStatus == KitchenItemStatus.DONE);
        boolean isTakeaway = ticket.getOrderType() == KitchenOrderType.TAKEAWAY;

        KitchenRealtimeEvent itemEvent = KitchenRealtimeEvent.builder()
                .eventType("ITEM_STATUS_CHANGED")
                .tenantId(item.getTenantId())
                .branchId(branchId)
                .orderId(ticket.getOrderId())
                .ticketId(ticket.getId())
                .ticketItemId(savedItem.getId())
                .orderItemId(savedItem.getOrderItemId())
                .prepAreaId(ticket.getPrepArea() != null ? ticket.getPrepArea().getId() : null)
                .productName(savedItem.getProductName())
                .quantity(savedItem.getQuantity())
                .status(nextStatus.name())
                .previousStatus(currentStatus.name())
                .orderType(ticket.getOrderType().name())
                .tableName(ticket.getTableName())
                .queueNo(ticket.getQueueNo())
                .hasSoundAlert(isDone)
                .callCustomer(isDone && isTakeaway)
                .message("Món " + savedItem.getProductName() + " đã chuyển sang " + nextStatus.name())
                .build();
        eventPublisher.publishEvent(itemEvent);

        if (ticketReady) {
            KitchenRealtimeEvent ticketReadyEvent = KitchenRealtimeEvent.builder()
                    .eventType("TICKET_READY")
                    .tenantId(ticket.getTenantId())
                    .branchId(branchId)
                    .orderId(ticket.getOrderId())
                    .ticketId(ticket.getId())
                    .prepAreaId(ticket.getPrepArea() != null ? ticket.getPrepArea().getId() : null)
                    .orderType(ticket.getOrderType().name())
                    .tableName(ticket.getTableName())
                    .queueNo(ticket.getQueueNo())
                    .status(KitchenTicketStatus.READY.name())
                    .hasSoundAlert(true)
                    .callCustomer(isTakeaway)
                    .message("Toàn bộ món trong phiếu " + ticket.getTicketNumber() + " đã hoàn tất! Sẵn sàng phục vụ.")
                    .build();
            eventPublisher.publishEvent(ticketReadyEvent);
        }

        return kitchenTicketMapper.toItemResponse(savedItem);
    }

    @Override
    @Transactional
    public UndoItemStatusResponse undoItemStatus(UUID branchId, UUID ticketItemId, UUID actorId, String actorName) {
        actorId = scopeGuard.actor(branchId, "OWNER", "MANAGER", "KITCHEN");
        KitchenTicketItem item = kitchenTicketItemRepository.findForUndoByIdAndTenantIdAndBranchId(ticketItemId,
                TenantContextHolder.requireTenantId(), branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket item not found: " + ticketItemId));
        scopeGuard.item(branchId, item);

        if (item.getStatus() == KitchenItemStatus.CANCELLED || item.getCancelledAt() != null) {
            throw new BadRequestException("Order cancellations cannot be undone in the kitchen");
        }
        KitchenItemStatus previousStatus = item.getPreviousStatus();
        if (previousStatus == null) {
            throw new BadRequestException("No previous status found to undo");
        }

        Instant lastChanged = item.getLastStatusChangedAt();
        if (lastChanged != null && Duration.between(lastChanged, Instant.now()).getSeconds() > UNDO_WINDOW_SECONDS) {
            throw new BadRequestException("Undo window of " + UNDO_WINDOW_SECONDS + " seconds has expired. Cannot undo.");
        }

        KitchenItemStatus currentStatus = item.getStatus();

        // Roll back status
        item.setStatus(previousStatus);
        item.setPreviousStatus(null);
        item.setLastStatusChangedAt(Instant.now());

        if (currentStatus == KitchenItemStatus.DONE) {
            item.setCompletedAt(null);
        } else if (currentStatus == KitchenItemStatus.IN_PROGRESS && previousStatus == KitchenItemStatus.QUEUED) {
            item.setStartedAt(null);
        }

        KitchenTicketItem savedItem = kitchenTicketItemRepository.save(item);

        // Record Undo history
        KitchenStatusHistory history = KitchenStatusHistory.builder()
                .tenantId(item.getTenantId())
                .branchId(branchId)
                .ticketItem(savedItem)
                .fromStatus(currentStatus)
                .toStatus(previousStatus)
                .actorId(actorId != null ? actorId : SYSTEM_ACTOR_ID)
                .actorName(actorName != null ? actorName : "Kitchen Staff")
                .isUndo(true)
                .build();
        kitchenStatusHistoryRepository.save(history);

        // Roll back ticket status accurately based on sibling items
        KitchenTicket ticket = item.getTicket();
        List<KitchenTicketItem> siblings = kitchenTicketItemRepository.findByTenantIdAndBranchIdAndTicketId(
                TenantContextHolder.requireTenantId(), branchId, ticket.getId());

        boolean allQueued = siblings.stream().allMatch(s ->
                s.getStatus() == KitchenItemStatus.QUEUED || s.getStatus() == KitchenItemStatus.CANCELLED);
        boolean allServed = siblings.stream().allMatch(s ->
                s.getStatus() == KitchenItemStatus.SERVED || s.getStatus() == KitchenItemStatus.CANCELLED);
        boolean allDoneOrServed = siblings.stream().allMatch(s ->
                s.getStatus() == KitchenItemStatus.DONE
                        || s.getStatus() == KitchenItemStatus.SERVED || s.getStatus() == KitchenItemStatus.CANCELLED);

        if (allQueued) {
            ticket.setStatus(KitchenTicketStatus.QUEUED);
            ticket.setStartedAt(null);
            ticket.setCompletedAt(null);
            ticket.setServedAt(null);
            kitchenTicketRepository.save(ticket);
        } else if (allServed) {
            ticket.setStatus(KitchenTicketStatus.SERVED);
            kitchenTicketRepository.save(ticket);
        } else if (allDoneOrServed) {
            ticket.setStatus(KitchenTicketStatus.READY);
            ticket.setServedAt(null);
            if (ticket.getCompletedAt() == null) {
                ticket.setCompletedAt(Instant.now());
            }
            kitchenTicketRepository.save(ticket);
        } else {
            ticket.setStatus(KitchenTicketStatus.IN_PROGRESS);
            if (ticket.getStartedAt() == null) {
                Instant earliestStart = siblings.stream()
                        .map(KitchenTicketItem::getStartedAt)
                        .filter(Objects::nonNull)
                        .min(Instant::compareTo)
                        .orElse(Instant.now());
                ticket.setStartedAt(earliestStart);
            }
            ticket.setCompletedAt(null);
            ticket.setServedAt(null);
            kitchenTicketRepository.save(ticket);
        }

        // Broadcast undo event
        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                .eventType("ITEM_UNDO")
                .tenantId(item.getTenantId())
                .branchId(branchId)
                .orderId(ticket.getOrderId())
                .ticketId(ticket.getId())
                .ticketItemId(savedItem.getId())
                .prepAreaId(ticket.getPrepArea() != null ? ticket.getPrepArea().getId() : null)
                .productName(savedItem.getProductName())
                .status(previousStatus.name())
                .previousStatus(currentStatus.name())
                .orderType(ticket.getOrderType().name())
                .tableName(ticket.getTableName())
                .queueNo(ticket.getQueueNo())
                .hasSoundAlert(false)
                .callCustomer(false)
                .message("Đã hoàn tác món " + savedItem.getProductName() + " về trạng thái " + previousStatus.name())
                .build());

        return UndoItemStatusResponse.builder()
                .itemId(savedItem.getId())
                .previousStatus(currentStatus)
                .currentStatus(previousStatus)
                .message("Trạng thái món đã được hoàn tác thành công về " + previousStatus.name())
                .build();
    }

    @Override
    @Transactional
    public KitchenTicketItemResponse markItemServed(UUID branchId, UUID ticketItemId, UUID actorId, String actorName) {
        actorId = scopeGuard.actor(branchId, "OWNER", "MANAGER", "KITCHEN", "CASHIER", "WAITER");
        KitchenTicketItem item = kitchenTicketItemRepository.findByIdAndTenantIdAndBranchId(ticketItemId,
                TenantContextHolder.requireTenantId(), branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket item not found: " + ticketItemId));
        scopeGuard.item(branchId, item);

        if (item.getStatus() != KitchenItemStatus.DONE) {
            throw new BadRequestException("Only items in DONE status can be marked as SERVED. Current status: " + item.getStatus());
        }

        return serve(branchId, item, actorId, actorName);
    }

    private KitchenTicketItemResponse serve(UUID branchId, KitchenTicketItem item, UUID actorId, String actorName) {
        Instant now = Instant.now();
        KitchenItemStatus previousStatus = item.getStatus();
        item.setPreviousStatus(previousStatus);
        item.setStatus(KitchenItemStatus.SERVED);
        item.setServedAt(now);
        item.setLastStatusChangedAt(now);

        KitchenTicketItem savedItem = kitchenTicketItemRepository.save(item);

        // Record history
        KitchenStatusHistory history = KitchenStatusHistory.builder()
                .tenantId(item.getTenantId())
                .branchId(branchId)
                .ticketItem(savedItem)
                .fromStatus(previousStatus)
                .toStatus(KitchenItemStatus.SERVED)
                .actorId(actorId != null ? actorId : SYSTEM_ACTOR_ID)
                .actorName(actorName != null ? actorName : "Cashier Staff")
                .isUndo(false)
                .build();
        kitchenStatusHistoryRepository.save(history);

        // Check if all items in ticket are served
        KitchenTicket ticket = item.getTicket();
        List<KitchenTicketItem> siblings = kitchenTicketItemRepository.findByTenantIdAndBranchIdAndTicketId(
                TenantContextHolder.requireTenantId(), branchId, ticket.getId());
        boolean allServed = siblings.stream().allMatch(s -> s.getStatus() == KitchenItemStatus.SERVED
                || s.getStatus() == KitchenItemStatus.CANCELLED);
        if (allServed && ticket.getStatus() != KitchenTicketStatus.SERVED) {
            ticket.setStatus(KitchenTicketStatus.SERVED);
            ticket.setServedAt(now);
            kitchenTicketRepository.save(ticket);
        }

        // Broadcast WebSocket event
        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                .eventType("ITEM_SERVED")
                .tenantId(item.getTenantId())
                .branchId(branchId)
                .orderId(ticket.getOrderId())
                .ticketId(ticket.getId())
                .ticketItemId(savedItem.getId())
                .prepAreaId(ticket.getPrepArea() != null ? ticket.getPrepArea().getId() : null)
                .productName(savedItem.getProductName())
                .status(KitchenItemStatus.SERVED.name())
                .orderType(ticket.getOrderType().name())
                .tableName(ticket.getTableName())
                .queueNo(ticket.getQueueNo())
                .hasSoundAlert(false)
                .callCustomer(false)
                .message("Món " + savedItem.getProductName() + " đã được phục vụ cho khách!")
                .build());

        return kitchenTicketMapper.toItemResponse(savedItem);
    }

    @Override
    @Transactional
    public KitchenTicketResponse markTicketServed(UUID branchId, UUID ticketId, UUID actorId, String actorName) {
        actorId = scopeGuard.actor(branchId, "OWNER", "MANAGER", "KITCHEN", "CASHIER", "WAITER");
        KitchenTicket ticket = kitchenTicketRepository.findByIdAndTenantIdAndBranchId(ticketId,
                TenantContextHolder.requireTenantId(), branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket not found: " + ticketId));
        scopeGuard.ticket(branchId, ticket);

        Instant now = Instant.now();
        List<KitchenTicketItem> items = kitchenTicketItemRepository
                .findForServingByTenantIdAndBranchIdAndTicketIdOrderById(
                TenantContextHolder.requireTenantId(), branchId, ticketId);
        for (KitchenTicketItem item : items) {
            if (item.getStatus() != KitchenItemStatus.SERVED && item.getStatus() != KitchenItemStatus.CANCELLED) {
                item.setPreviousStatus(item.getStatus());
                item.setStatus(KitchenItemStatus.SERVED);
                item.setServedAt(now);
                item.setLastStatusChangedAt(now);
                kitchenTicketItemRepository.save(item);

                KitchenStatusHistory history = KitchenStatusHistory.builder()
                        .tenantId(item.getTenantId())
                        .branchId(branchId)
                        .ticketItem(item)
                        .fromStatus(item.getPreviousStatus())
                        .toStatus(KitchenItemStatus.SERVED)
                        .actorId(actorId != null ? actorId : SYSTEM_ACTOR_ID)
                        .actorName(actorName != null ? actorName : "Cashier Staff")
                        .isUndo(false)
                        .build();
                kitchenStatusHistoryRepository.save(history);
            }
        }

        ticket.setStatus(KitchenTicketStatus.SERVED);
        ticket.setServedAt(now);
        KitchenTicket savedTicket = kitchenTicketRepository.save(ticket);

        // Broadcast event
        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                .eventType("TICKET_SERVED")
                .tenantId(ticket.getTenantId())
                .branchId(branchId)
                .orderId(ticket.getOrderId())
                .ticketId(ticket.getId())
                .prepAreaId(ticket.getPrepArea() != null ? ticket.getPrepArea().getId() : null)
                .orderType(ticket.getOrderType().name())
                .tableName(ticket.getTableName())
                .queueNo(ticket.getQueueNo())
                .status(KitchenTicketStatus.SERVED.name())
                .hasSoundAlert(false)
                .callCustomer(false)
                .message("Phiếu " + ticket.getTicketNumber() + " đã được phục vụ hoàn tất!")
                .build());

        return kitchenTicketMapper.toResponse(savedTicket);
    }

    @Override
    @Transactional
    public PrintTicketResponse printTicket(UUID branchId, UUID ticketId, boolean isReprint) {
        scopeGuard.actor(branchId, "OWNER", "MANAGER", "KITCHEN", "CASHIER");
        KitchenTicket ticket = kitchenTicketRepository.findByIdAndTenantIdAndBranchId(ticketId,
                TenantContextHolder.requireTenantId(), branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket not found: " + ticketId));
        scopeGuard.ticket(branchId, ticket);

        Instant now = Instant.now();
        ticket.setPrintedAt(now);
        kitchenTicketRepository.save(ticket);

        String prepAreaName = ticket.getPrepArea() != null && ticket.getPrepArea().getAreaName() != null
                ? ticket.getPrepArea().getAreaName()
                : "KHU CHẾ BIẾN";

        StringBuilder sb = new StringBuilder();
        sb.append("================================\n");
        sb.append("        PHIẾU CHẾ BIẾN\n");
        sb.append("       ").append(prepAreaName.toUpperCase()).append("\n");
        if (isReprint) {
            sb.append("     *** BẢN IN LẠI ***\n");
        }
        sb.append("================================\n");
        sb.append("Số đơn: ")
                .append(ticket.getQueueNo() != null ? ticket.getQueueNo() : ticket.getOrderId().toString().substring(0, 8)).append("\n");
        sb.append("Loại đơn: ").append(ticket.getOrderType().name()).append("\n");
        sb.append("Thời gian: ").append(DateTimeFormatter.ISO_INSTANT.format(now)).append("\n");
        sb.append("--------------------------------\n");
        sb.append(String.format("%-4s %-20s\n", "SL", "TÊN MÓN"));
        sb.append("--------------------------------\n");

        List<KitchenTicketItem> items = kitchenTicketItemRepository.findByTenantIdAndBranchIdAndTicketId(
                TenantContextHolder.requireTenantId(), branchId, ticket.getId());
        for (KitchenTicketItem item : items) {
            String name = item.getProductName() != null ? item.getProductName() : "Món";
            sb.append(String.format("%-4d %-20s\n", item.getQuantity(), name));
            if (item.getNote() != null && !item.getNote().isBlank()) {
                sb.append("   * Ghi chú: ").append(item.getNote()).append("\n");
            }
        }
        sb.append("================================\n\n\n");

        byte[] escInit = new byte[]{0x1B, 0x40};
        byte[] contentBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] escCut = new byte[]{0x1D, 0x56, 0x41, 0x00};
        byte[] fullEscPos = new byte[escInit.length + contentBytes.length + escCut.length];
        System.arraycopy(escInit, 0, fullEscPos, 0, escInit.length);
        System.arraycopy(contentBytes, 0, fullEscPos, escInit.length, contentBytes.length);
        System.arraycopy(escCut, 0, fullEscPos, escInit.length + contentBytes.length, escCut.length);

        return PrintTicketResponse.builder()
                .ticketId(ticket.getId())
                .orderId(ticket.getOrderId())
                .prepAreaName(prepAreaName)
                .orderType(ticket.getOrderType().name())
                .queueNo(ticket.getQueueNo())
                .isReprint(isReprint)
                .printedAt(now)
                .printContent(sb.toString())
                .escPosBase64(Base64.getEncoder().encodeToString(fullEscPos))
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public KitchenMetricsSummary getMetricsSummary(UUID branchId) {
        scopeGuard.actor(branchId, "OWNER", "MANAGER", "KITCHEN");
        List<KitchenTicket> tickets;
        if (scopeGuard.restrictedToAssignedStations(branchId)) {
            Set<UUID> stationIds = scopeGuard.stations(branchId, null);
            tickets = stationIds.isEmpty() ? List.of() : kitchenTicketRepository
                    .findByTenantIdAndBranchIdAndPrepAreaIdInOrderByReceivedAtAsc(
                            TenantContextHolder.requireTenantId(), branchId, stationIds);
        } else {
            tickets = kitchenTicketRepository.findScopedTickets(TenantContextHolder.requireTenantId(), branchId, null);
        }

        long queued = 0;
        long inProgress = 0;
        long ready = 0;
        long overdue = 0;
        double totalPrepTime = 0;
        int prepCount = 0;

        Instant now = Instant.now();

        for (KitchenTicket t : tickets) {
            if (t.getStatus() == KitchenTicketStatus.QUEUED) {
                queued++;
            } else if (t.getStatus() == KitchenTicketStatus.IN_PROGRESS) {
                inProgress++;
            } else if (t.getStatus() == KitchenTicketStatus.READY) {
                ready++;
            }

            Instant endInstant;
            if (t.getServedAt() != null) {
                endInstant = t.getServedAt();
            } else if (t.getCompletedAt() != null) {
                endInstant = t.getCompletedAt();
            } else {
                endInstant = now;
            }
            long waitingSec = Duration.between(t.getReceivedAt(), endInstant).getSeconds();
            int threshold = t.getWarningThresholdMinutes() != null ? t.getWarningThresholdMinutes() : 15;
            if (t.getStatus() != KitchenTicketStatus.SERVED && t.getStatus() != KitchenTicketStatus.CANCELLED
                    && waitingSec > (threshold * 60L)) {
                overdue++;
            }

            if (t.getCompletedAt() != null && t.getStartedAt() != null) {
                totalPrepTime += Duration.between(t.getStartedAt(), t.getCompletedAt()).getSeconds();
                prepCount++;
            }
        }

        double avgPrepTime = prepCount > 0 ? (totalPrepTime / prepCount) : 0.0;

        return KitchenMetricsSummary.builder()
                .totalQueuedTickets(queued)
                .totalInProgressTickets(inProgress)
                .totalReadyTickets(ready)
                .totalOverdueTickets(overdue)
                .averagePrepTimeSeconds(avgPrepTime)
                .build();
    }
}
