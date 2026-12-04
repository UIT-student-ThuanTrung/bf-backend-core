package com.bf.kitchen.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.kitchen.entity.KitchenInbox;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.security.OrderRoutingSecurityConfig;
import com.bf.kitchen.service.KitchenTicketReceiveService;
import com.bf.kitchen.service.KitchenTicketReceiveService.Admission;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceiveCommand;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceiveItem;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceivePart;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceiveRejected;
import com.bf.kitchen.service.KitchenTicketReceiveService.Rejection;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/internal/kitchen")
@Slf4j
@RequiredArgsConstructor
@Tag(
        name = "Internal Kitchen Receiver",
        description =
                "Internal APIs for order-service to deliver kitchen tickets, cancellations,"
                        + " modifications, and table moves with durable ACK (US-10, US-11, US-29)")
public class InternalKitchenReceiverController {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PartDto(
            UUID partId,
            UUID orderItemId,
            UUID ticketId,
            int quantity,
            Object references,
            Instant committedAt,
            UUID prepAreaId) {
        public PartDto(
                UUID partId,
                UUID orderItemId,
                UUID ticketId,
                int quantity,
                Object references,
                Instant committedAt) {
            this(partId, orderItemId, ticketId, quantity, references, committedAt, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ItemDto(
            UUID orderItemId,
            Object quote,
            int quantity,
            String note,
            String progress,
            Instant addedAt,
            String status,
            UUID createdBy,
            Instant createdAt) {
        public ItemDto(
                UUID orderItemId,
                Object quote,
                int quantity,
                String note,
                String progress,
                Instant addedAt) {
            this(orderItemId, quote, quantity, note, progress, addedAt, null, null, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record KitchenEventDto(
            @NotNull UUID eventId,
            @NotNull UUID orderId,
            @NotNull UUID batchId,
            @NotNull UUID ticketId,
            @NotNull UUID prepAreaId,
            @NotNull Instant committedAt,
            @NotNull List<PartDto> parts,
            @NotNull List<ItemDto> items,
            UUID tableId,
            String tableName,
            String orderCode) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TakeawayKitchenEventDto(
            int schemaVersion,
            @NotNull UUID eventId,
            @NotNull UUID orderId,
            @NotNull UUID batchId,
            @NotNull UUID ticketId,
            @NotNull UUID prepAreaId,
            @NotNull Instant committedAt,
            @NotNull List<PartDto> parts,
            @NotNull List<ItemDto> items,
            String orderType,
            String queueNo,
            LocalDate businessDate,
            String orderCode) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CancelKitchenItemDto(
            @NotNull UUID eventId,
            @NotNull UUID orderId,
            @NotNull UUID orderItemId,
            String reason) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ModifyKitchenItemDto(
            @NotNull UUID eventId,
            @NotNull UUID orderId,
            @NotNull UUID orderItemId,
            Integer quantity,
            String note,
            String optionsSummary,
            String modificationSummary) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MoveTableKitchenDto(
            @NotNull UUID eventId,
            @NotNull UUID orderId,
            UUID oldTableId,
            @NotNull UUID newTableId,
            String newTableName) {}

    public record DurableAck(UUID eventId, boolean durable) {}

    private final KitchenTicketRepository ticketRepository;
    private final KitchenInboxRepository inboxRepository;
    private final KitchenEventPublisher eventPublisher;
    private final KitchenTicketReceiveService receiveService;

    @ExceptionHandler(ReceiveRejected.class)
    ResponseEntity<ApiResponse<Void>> receiptFailure(ReceiveRejected failure) {
        int status = failure.reason() == Rejection.INVALID_RECEIPT ? 400 : 409;
        return ResponseEntity.status(status)
                .body(
                        ApiResponse.error(
                                status,
                                "Receipt rejected",
                                Map.of("errorCode", failure.reason().name())));
    }

    private Admission validateCaller(String supplied, String action) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null
                && auth.getPrincipal() instanceof OrderRoutingSecurityConfig.ServicePrincipal) {
            OrderRoutingSecurityConfig.require(action);
            return Admission.SERVICE;
        }
        validateSecret(supplied);
        return Admission.LEGACY;
    }

    @Value("${kitchen.order-secret:${KITCHEN_ORDER_SECRET:}}")
    private String orderSecret;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:}}")
    private String gatewaySecret;

    @Operation(summary = "Receive dine-in ticket batch (Internal)")
    @PostMapping(
            value = "/receive",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DurableAck>> receive(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody KitchenEventDto event) {

        Admission admission = validateCaller(internalSecret, "KITCHEN_TICKET_RECEIVE_DINE_IN");
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }

        var result =
                receiveService.receive(
                        new ReceiveCommand(
                                event.eventId(),
                                event.orderId(),
                                event.batchId(),
                                event.ticketId(),
                                event.prepAreaId(),
                                "DINE_IN",
                                event.tableId(),
                                event.tableName(),
                                null,
                                null,
                                event.orderCode(),
                                tenantId,
                                branchId,
                                receiveParts(event.parts()),
                                receiveItems(event.items()),
                                event.committedAt(),
                                0,
                                "DINE_IN",
                                admission));
        return ResponseEntity.ok(
                ApiResponse.success(new DurableAck(result.eventId(), result.durable())));
    }

    @Operation(summary = "Receive takeaway ticket batch (Internal)")
    @PostMapping(
            value = "/receive-takeaway",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DurableAck>> receiveTakeaway(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody TakeawayKitchenEventDto event) {

        Admission admission = validateCaller(internalSecret, "KITCHEN_TICKET_RECEIVE_TAKEAWAY");
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }

        var result =
                receiveService.receive(
                        new ReceiveCommand(
                                event.eventId(),
                                event.orderId(),
                                event.batchId(),
                                event.ticketId(),
                                event.prepAreaId(),
                                "TAKEAWAY",
                                null,
                                null,
                                event.queueNo(),
                                event.businessDate(),
                                event.orderCode(),
                                tenantId,
                                branchId,
                                receiveParts(event.parts()),
                                receiveItems(event.items()),
                                event.committedAt(),
                                event.schemaVersion(),
                                event.orderType(),
                                admission));
        return ResponseEntity.ok(
                ApiResponse.success(new DurableAck(result.eventId(), result.durable())));
    }

    @Operation(summary = "Cancel kitchen ticket item (Internal - US-10, US-29)")
    @PostMapping(
            value = "/cancel-item",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    public ResponseEntity<ApiResponse<DurableAck>> cancelItem(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody CancelKitchenItemDto event) {

        validateSecret(internalSecret);
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }

        var existingInbox = inboxRepository.findByEventId(event.eventId());
        if (existingInbox.isPresent()) {
            return ResponseEntity.ok(ApiResponse.success(new DurableAck(event.eventId(), true)));
        }

        KitchenInbox inbox =
                KitchenInbox.builder()
                        .eventId(event.eventId())
                        .orderId(event.orderId())
                        .batchId(event.orderId())
                        .ticketId(event.orderItemId())
                        .payloadHash("CANCEL_ITEM:" + event.orderItemId())
                        .build();
        inboxRepository.save(inbox);

        Instant now = Instant.now();
        var tickets =
                ticketRepository.findByTenantIdAndBranchIdAndOrderId(
                        tenantId, branchId, event.orderId());
        for (var ticket : tickets) {
            List<KitchenTicketItem> cancelledItems = new ArrayList<>();
            for (var item : ticket.getItems()) {
                if (event.orderItemId().equals(item.getOrderItemId())) {
                    item.setPreviousStatus(item.getStatus());
                    item.setStatus(KitchenItemStatus.CANCELLED);
                    item.setCancelReason(event.reason());
                    item.setCancelledAt(now);
                    item.setLastStatusChangedAt(now);
                    item.setAlertAcknowledgedAt(null);
                    cancelledItems.add(item);
                }
            }
            if (!cancelledItems.isEmpty()) {
                ticket.setHasUnacknowledgedAlert(true);
                ticket.updateStatusFromItems();
                KitchenTicket savedTicket = ticketRepository.save(ticket);

                if (eventPublisher != null) {
                    for (KitchenTicketItem cancelled : cancelledItems) {
                        eventPublisher.publishEvent(
                                KitchenRealtimeEvent.builder()
                                        .eventType("ITEM_CANCELLED")
                                        .tenantId(tenantId)
                                        .branchId(branchId)
                                        .orderId(event.orderId())
                                        .orderCode(savedTicket.getOrderCode())
                                        .ticketId(savedTicket.getId())
                                        .ticketItemId(cancelled.getId())
                                        .orderItemId(cancelled.getOrderItemId())
                                        .prepAreaId(savedTicket.getPrepAreaId())
                                        .productName(cancelled.getProductName())
                                        .quantity(cancelled.getQuantity())
                                        .status(KitchenItemStatus.CANCELLED.name())
                                        .previousStatus(
                                                cancelled.getPreviousStatus() != null
                                                        ? cancelled.getPreviousStatus().name()
                                                        : null)
                                        .orderType(savedTicket.getOrderType().name())
                                        .tableName(savedTicket.getTableName())
                                        .queueNo(savedTicket.getQueueNo())
                                        .cancelReason(event.reason())
                                        .sequenceNo(savedTicket.getSequenceNo())
                                        .hasSoundAlert(true)
                                        .callCustomer(false)
                                        .message(
                                                "HỦY MÓN: "
                                                        + cancelled.getProductName()
                                                        + (event.reason() != null
                                                                        && !event.reason().isBlank()
                                                                ? " (" + event.reason() + ")"
                                                                : ""))
                                        .build());
                    }
                }
            }
        }

        return ResponseEntity.ok(ApiResponse.success(new DurableAck(event.eventId(), true)));
    }

    @Operation(summary = "Modify kitchen ticket item after send (Internal - US-10, US-29)")
    @PostMapping(
            value = "/modify-item",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    public ResponseEntity<ApiResponse<DurableAck>> modifyItem(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody ModifyKitchenItemDto event) {

        validateSecret(internalSecret);
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }

        var existingInbox = inboxRepository.findByEventId(event.eventId());
        if (existingInbox.isPresent()) {
            return ResponseEntity.ok(ApiResponse.success(new DurableAck(event.eventId(), true)));
        }

        KitchenInbox inbox =
                KitchenInbox.builder()
                        .eventId(event.eventId())
                        .orderId(event.orderId())
                        .batchId(event.orderId())
                        .ticketId(event.orderItemId())
                        .payloadHash("MODIFY_ITEM:" + event.orderItemId())
                        .build();
        inboxRepository.save(inbox);

        Instant now = Instant.now();
        var tickets =
                ticketRepository.findByTenantIdAndBranchIdAndOrderId(
                        tenantId, branchId, event.orderId());
        for (var ticket : tickets) {
            List<KitchenTicketItem> modifiedItems = new ArrayList<>();
            for (var item : ticket.getItems()) {
                if (event.orderItemId().equals(item.getOrderItemId())) {
                    if (event.quantity() != null && event.quantity() >= 1) {
                        item.setQuantity(event.quantity());
                    }
                    if (event.note() != null) {
                        item.setNote(event.note());
                    }
                    if (event.optionsSummary() != null) {
                        item.setOptionsSummary(event.optionsSummary());
                    }
                    item.setModified(true);
                    String summary =
                            (event.modificationSummary() != null
                                            && !event.modificationSummary().isBlank())
                                    ? event.modificationSummary()
                                    : buildModificationSummary(event);
                    item.setModificationSummary(summary);
                    item.setModifiedAt(now);
                    item.setAlertAcknowledgedAt(null);
                    modifiedItems.add(item);
                }
            }
            if (!modifiedItems.isEmpty()) {
                ticket.setHasUnacknowledgedAlert(true);
                KitchenTicket savedTicket = ticketRepository.save(ticket);

                if (eventPublisher != null) {
                    for (KitchenTicketItem mod : modifiedItems) {
                        eventPublisher.publishEvent(
                                KitchenRealtimeEvent.builder()
                                        .eventType("ITEM_MODIFIED")
                                        .tenantId(tenantId)
                                        .branchId(branchId)
                                        .orderId(event.orderId())
                                        .orderCode(savedTicket.getOrderCode())
                                        .ticketId(savedTicket.getId())
                                        .ticketItemId(mod.getId())
                                        .orderItemId(mod.getOrderItemId())
                                        .prepAreaId(savedTicket.getPrepAreaId())
                                        .productName(mod.getProductName())
                                        .quantity(mod.getQuantity())
                                        .status(mod.getStatus().name())
                                        .orderType(savedTicket.getOrderType().name())
                                        .tableName(savedTicket.getTableName())
                                        .queueNo(savedTicket.getQueueNo())
                                        .modificationSummary(mod.getModificationSummary())
                                        .sequenceNo(savedTicket.getSequenceNo())
                                        .hasSoundAlert(true)
                                        .callCustomer(false)
                                        .message(
                                                "SỬA MÓN: "
                                                        + mod.getProductName()
                                                        + " - "
                                                        + mod.getModificationSummary())
                                        .build());
                    }
                }
            }
        }

        return ResponseEntity.ok(ApiResponse.success(new DurableAck(event.eventId(), true)));
    }

    @Operation(summary = "Notify kitchen of table move (Internal)")
    @PostMapping(
            value = "/move-table",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    public ResponseEntity<ApiResponse<DurableAck>> moveTable(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody MoveTableKitchenDto event) {

        validateSecret(internalSecret);
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }

        var existingInbox = inboxRepository.findByEventId(event.eventId());
        if (existingInbox.isPresent()) {
            return ResponseEntity.ok(ApiResponse.success(new DurableAck(event.eventId(), true)));
        }

        KitchenInbox inbox =
                KitchenInbox.builder()
                        .eventId(event.eventId())
                        .orderId(event.orderId())
                        .batchId(event.orderId())
                        .ticketId(event.newTableId())
                        .payloadHash("MOVE_TABLE:" + event.newTableId())
                        .build();
        inboxRepository.save(inbox);

        var tickets =
                ticketRepository.findByTenantIdAndBranchIdAndOrderId(
                        tenantId, branchId, event.orderId());
        for (var ticket : tickets) {
            if (ticket.getStatus() == KitchenTicketStatus.SERVED
                    || ticket.getStatus() == KitchenTicketStatus.CANCELLED) {
                continue;
            }
            String oldTableName = ticket.getTableName();
            ticket.setTableId(event.newTableId());
            String resolvedTableName =
                    (event.newTableName() != null && !event.newTableName().isBlank())
                            ? event.newTableName()
                            : "Bàn " + event.newTableId().toString().substring(0, 6).toUpperCase();
            ticket.setTableName(resolvedTableName);
            ticket.setHasUnacknowledgedAlert(true);
            KitchenTicket savedTicket = ticketRepository.save(ticket);

            if (eventPublisher != null) {
                eventPublisher.publishEvent(
                        KitchenRealtimeEvent.builder()
                                .eventType("TABLE_MOVED")
                                .tenantId(tenantId)
                                .branchId(branchId)
                                .orderId(event.orderId())
                                .orderCode(savedTicket.getOrderCode())
                                .ticketId(savedTicket.getId())
                                .prepAreaId(savedTicket.getPrepAreaId())
                                .orderType(savedTicket.getOrderType().name())
                                .tableName(resolvedTableName)
                                .status(savedTicket.getStatus().name())
                                .sequenceNo(savedTicket.getSequenceNo())
                                .hasSoundAlert(true)
                                .callCustomer(false)
                                .message(
                                        "CHUYỂN BÀN: "
                                                + (oldTableName != null ? oldTableName : "Bàn cũ")
                                                + " → "
                                                + resolvedTableName)
                                .build());
            }
        }

        return ResponseEntity.ok(ApiResponse.success(new DurableAck(event.eventId(), true)));
    }

    private static List<ReceivePart> receiveParts(List<PartDto> parts) {
        return parts == null
                ? null
                : parts.stream()
                        .map(
                                part ->
                                        part == null
                                                ? null
                                                : new ReceivePart(
                                                        part.partId(),
                                                        part.orderItemId(),
                                                        part.ticketId(),
                                                        part.quantity(),
                                                        part.references(),
                                                        part.committedAt(),
                                                        part.prepAreaId()))
                        .toList();
    }

    private static List<ReceiveItem> receiveItems(List<ItemDto> items) {
        return items == null
                ? null
                : items.stream()
                        .map(
                                item ->
                                        item == null
                                                ? null
                                                : new ReceiveItem(
                                                        item.orderItemId(),
                                                        item.quote(),
                                                        item.quantity(),
                                                        item.note(),
                                                        item.progress(),
                                                        item.addedAt(),
                                                        item.status(),
                                                        item.createdBy(),
                                                        item.createdAt()))
                        .toList();
    }

    private String buildModificationSummary(ModifyKitchenItemDto event) {
        List<String> parts = new ArrayList<>();
        if (event.quantity() != null) {
            parts.add("SL: " + event.quantity());
        }
        if (event.optionsSummary() != null && !event.optionsSummary().isBlank()) {
            parts.add("Tùy chọn: " + event.optionsSummary());
        }
        if (event.note() != null && !event.note().isBlank()) {
            parts.add("Ghi chú: " + event.note());
        }
        return parts.isEmpty() ? "Cập nhật món" : String.join(" | ", parts);
    }

    private void validateSecret(String supplied) {
        if (orderSecret == null
                || orderSecret.isBlank()
                || supplied == null
                || supplied.isBlank()
                || orderSecret.equals(gatewaySecret)
                || !MessageDigest.isEqual(
                        orderSecret.getBytes(StandardCharsets.UTF_8),
                        supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new UnauthorizedException("Invalid internal secret");
        }
    }
}
