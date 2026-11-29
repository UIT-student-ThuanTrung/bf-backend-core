package com.bf.kitchen.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.exception.UnauthorizedException;
import com.bf.kitchen.dto.response.KitchenTicketResponse;
import com.bf.kitchen.entity.KitchenInbox;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenOrderType;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import com.bf.kitchen.mapper.KitchenTicketMapper;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.KdsStationHealthService;
import com.bf.kitchen.service.PrepAreaMappingService;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.security.OrderRoutingSecurityConfig;
import com.fasterxml.jackson.databind.SerializationFeature;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.HexFormat;
import java.util.TreeMap;
import java.util.Objects;
import java.util.Collection;
import java.util.ArrayList;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import java.util.HashMap;
import java.util.HashSet;

@RestController
@RequestMapping("/internal/kitchen")
@Slf4j
@Tag(name = "Internal Kitchen Receiver", description = "Internal APIs for order-service to deliver kitchen tickets, cancellations, modifications, and table moves with durable ACK (US-10, US-11, US-29)")
public class InternalKitchenReceiverController {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PartDto(UUID partId, UUID orderItemId, UUID ticketId, int quantity, Object references, Instant committedAt, UUID prepAreaId) {
        public PartDto(UUID partId, UUID orderItemId, UUID ticketId, int quantity, Object references, Instant committedAt) {
            this(partId, orderItemId, ticketId, quantity, references, committedAt, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ItemDto(UUID orderItemId, Object quote, int quantity, String note, String progress, Instant addedAt,
                          String status, UUID createdBy, Instant createdAt) {
        public ItemDto(UUID orderItemId, Object quote, int quantity, String note, String progress, Instant addedAt) {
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
            String orderCode
    ) {}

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
            String orderCode
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CancelKitchenItemDto(
            @NotNull UUID eventId,
            @NotNull UUID orderId,
            @NotNull UUID orderItemId,
            String reason
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ModifyKitchenItemDto(
            @NotNull UUID eventId,
            @NotNull UUID orderId,
            @NotNull UUID orderItemId,
            Integer quantity,
            String note,
            String optionsSummary,
            String modificationSummary
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MoveTableKitchenDto(
            @NotNull UUID eventId,
            @NotNull UUID orderId,
            UUID oldTableId,
            @NotNull UUID newTableId,
            String newTableName
    ) {}

    public record DurableAck(UUID eventId, boolean durable) {}

    private final KitchenTicketRepository ticketRepository;
    private final KitchenInboxRepository inboxRepository;
    private final PrepAreaRepository prepAreaRepository;
    private final KitchenEventPublisher eventPublisher;
    private final KitchenTicketMapper ticketMapper;
    private final KdsStationHealthService stationHealthService;
    private final PrepAreaMappingService prepAreaMappingService;
    private final JdbcTemplate receiptJdbc;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
            .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false);

    public static final class ReceiptFailure extends RuntimeException {
        final int status;
        final String code;
        ReceiptFailure(int status, String code) { super(code); this.status = status; this.code = code; }
    }

    @ExceptionHandler(ReceiptFailure.class)
    ResponseEntity<ApiResponse<Void>> receiptFailure(ReceiptFailure failure) {
        return ResponseEntity.status(failure.status).body(ApiResponse.error(failure.status, "Receipt rejected", Map.of("errorCode", failure.code)));
    }

    private void validateCaller(String supplied, String action) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof OrderRoutingSecurityConfig.ServicePrincipal) {
            OrderRoutingSecurityConfig.require(action);
        } else {
            validateSecret(supplied);
        }
    }

    @Value("${kitchen.order-secret:${KITCHEN_ORDER_SECRET:}}")
    private String orderSecret;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:}}")
    private String gatewaySecret;

    public InternalKitchenReceiverController(
            KitchenTicketRepository ticketRepository,
            KitchenInboxRepository inboxRepository,
            PrepAreaRepository prepAreaRepository,
            KitchenEventPublisher eventPublisher) {
        this(ticketRepository, inboxRepository, prepAreaRepository, eventPublisher, null, new KitchenTicketMapper(), null, null);
    }

    public InternalKitchenReceiverController(
            KitchenTicketRepository ticketRepository,
            KitchenInboxRepository inboxRepository,
            PrepAreaRepository prepAreaRepository,
            KitchenEventPublisher eventPublisher,
            JdbcTemplate receiptJdbc) {
        this(ticketRepository, inboxRepository, prepAreaRepository, eventPublisher, receiptJdbc, new KitchenTicketMapper(), null, null);
    }

    @Autowired
    public InternalKitchenReceiverController(
            KitchenTicketRepository ticketRepository,
            KitchenInboxRepository inboxRepository,
            PrepAreaRepository prepAreaRepository,
            KitchenEventPublisher eventPublisher,
            @Autowired(required = false) JdbcTemplate receiptJdbc,
            @Autowired(required = false) KitchenTicketMapper ticketMapper,
            @Autowired(required = false) KdsStationHealthService stationHealthService,
            @Autowired(required = false) PrepAreaMappingService prepAreaMappingService) {
        this.ticketRepository = ticketRepository;
        this.inboxRepository = inboxRepository;
        this.prepAreaRepository = prepAreaRepository;
        this.eventPublisher = eventPublisher;
        this.receiptJdbc = receiptJdbc;
        this.ticketMapper = ticketMapper != null ? ticketMapper : new KitchenTicketMapper();
        this.stationHealthService = stationHealthService;
        this.prepAreaMappingService = prepAreaMappingService;
    }

    @Operation(summary = "Receive dine-in ticket batch (Internal)")
    @PostMapping(value = "/receive", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    public ResponseEntity<ApiResponse<DurableAck>> receive(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody KitchenEventDto event) {

        validateCaller(internalSecret, "KITCHEN_TICKET_RECEIVE_DINE_IN");
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }

        return ResponseEntity.ok(ApiResponse.success(processTicket(
                event.eventId(), event.orderId(), event.batchId(), event.ticketId(),
                event.prepAreaId(), "DINE_IN", event.tableId(), event.tableName(),
                null, null, event.orderCode(),
                tenantId, branchId, event.parts(), event.items(),
                event.committedAt(), 0, "DINE_IN"
        )));
    }

    @Operation(summary = "Receive takeaway ticket batch (Internal)")
    @PostMapping(value = "/receive-takeaway", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    public ResponseEntity<ApiResponse<DurableAck>> receiveTakeaway(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody TakeawayKitchenEventDto event) {

        validateCaller(internalSecret, "KITCHEN_TICKET_RECEIVE_TAKEAWAY");
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }

        return ResponseEntity.ok(ApiResponse.success(processTicket(
                event.eventId(), event.orderId(), event.batchId(), event.ticketId(),
                event.prepAreaId(), "TAKEAWAY", null, null,
                event.queueNo(), event.businessDate(), event.orderCode(),
                tenantId, branchId, event.parts(), event.items(),
                event.committedAt(), event.schemaVersion(), event.orderType()
        )));
    }

    @Operation(summary = "Cancel kitchen ticket item (Internal - US-10, US-29)")
    @PostMapping(value = "/cancel-item", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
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

        KitchenInbox inbox = KitchenInbox.builder()
                .eventId(event.eventId())
                .orderId(event.orderId())
                .batchId(event.orderId())
                .ticketId(event.orderItemId())
                .payloadHash("CANCEL_ITEM:" + event.orderItemId())
                .build();
        inboxRepository.save(inbox);

        Instant now = Instant.now();
        var tickets = ticketRepository.findByTenantIdAndBranchIdAndOrderId(tenantId, branchId, event.orderId());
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
                        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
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
                                .previousStatus(cancelled.getPreviousStatus() != null ? cancelled.getPreviousStatus().name() : null)
                                .orderType(savedTicket.getOrderType().name())
                                .tableName(savedTicket.getTableName())
                                .queueNo(savedTicket.getQueueNo())
                                .cancelReason(event.reason())
                                .sequenceNo(savedTicket.getSequenceNo())
                                .hasSoundAlert(true)
                                .callCustomer(false)
                                .message("HỦY MÓN: " + cancelled.getProductName()
                                        + (event.reason() != null && !event.reason().isBlank() ? " (" + event.reason() + ")" : ""))
                                .build());
                    }
                }
            }
        }

        return ResponseEntity.ok(ApiResponse.success(new DurableAck(event.eventId(), true)));
    }

    @Operation(summary = "Modify kitchen ticket item after send (Internal - US-10, US-29)")
    @PostMapping(value = "/modify-item", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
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

        KitchenInbox inbox = KitchenInbox.builder()
                .eventId(event.eventId())
                .orderId(event.orderId())
                .batchId(event.orderId())
                .ticketId(event.orderItemId())
                .payloadHash("MODIFY_ITEM:" + event.orderItemId())
                .build();
        inboxRepository.save(inbox);

        Instant now = Instant.now();
        var tickets = ticketRepository.findByTenantIdAndBranchIdAndOrderId(tenantId, branchId, event.orderId());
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
                    String summary = (event.modificationSummary() != null && !event.modificationSummary().isBlank())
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
                        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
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
                                .message("SỬA MÓN: " + mod.getProductName() + " - " + mod.getModificationSummary())
                                .build());
                    }
                }
            }
        }

        return ResponseEntity.ok(ApiResponse.success(new DurableAck(event.eventId(), true)));
    }

    @Operation(summary = "Notify kitchen of table move (Internal)")
    @PostMapping(value = "/move-table", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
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

        KitchenInbox inbox = KitchenInbox.builder()
                .eventId(event.eventId())
                .orderId(event.orderId())
                .batchId(event.orderId())
                .ticketId(event.newTableId())
                .payloadHash("MOVE_TABLE:" + event.newTableId())
                .build();
        inboxRepository.save(inbox);

        var tickets = ticketRepository.findByTenantIdAndBranchIdAndOrderId(tenantId, branchId, event.orderId());
        for (var ticket : tickets) {
            if (ticket.getStatus() == KitchenTicketStatus.SERVED || ticket.getStatus() == KitchenTicketStatus.CANCELLED) {
                continue;
            }
            String oldTableName = ticket.getTableName();
            ticket.setTableId(event.newTableId());
            String resolvedTableName = (event.newTableName() != null && !event.newTableName().isBlank())
                    ? event.newTableName()
                    : "Bàn " + event.newTableId().toString().substring(0, 6).toUpperCase();
            ticket.setTableName(resolvedTableName);
            ticket.setHasUnacknowledgedAlert(true);
            KitchenTicket savedTicket = ticketRepository.save(ticket);

            if (eventPublisher != null) {
                eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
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
                        .message("CHUYỂN BÀN: " + (oldTableName != null ? oldTableName : "Bàn cũ") + " → " + resolvedTableName)
                        .build());
            }
        }

        return ResponseEntity.ok(ApiResponse.success(new DurableAck(event.eventId(), true)));
    }

    private DurableAck processTicket(
            UUID eventId, UUID orderId, UUID batchId, UUID ticketId, UUID prepAreaId,
            String orderType, UUID tableId, String tableName,
            String queueNo, LocalDate businessDate, String orderCode,
            UUID tenantId, UUID branchId, List<PartDto> parts, List<ItemDto> items,
            Instant committedAt, int schemaVersion, String advertisedOrderType) {

        if (receiptJdbc != null) {
            // Serialize the absent-row race in this PostgreSQL transaction without changing schema.
            try {
                receiptJdbc.queryForObject("select pg_advisory_xact_lock(?)", Object.class,
                        eventId.getMostSignificantBits() ^ eventId.getLeastSignificantBits());
            } catch (Exception ignored) {
                // Non-PostgreSQL database fallback in test environments (e.g. H2)
            }
        }

        var envelope = new TreeMap<String, Object>();
        envelope.put("domain", "BF_KITCHEN_RECEIPT_V1");
        envelope.put("action", "TAKEAWAY".equals(orderType) ? "KITCHEN_TICKET_RECEIVE_TAKEAWAY" : "KITCHEN_TICKET_RECEIVE_DINE_IN");
        envelope.put("schemaVersion", schemaVersion);
        envelope.put("advertisedOrderType", advertisedOrderType);
        envelope.put("tenantId", tenantId);
        envelope.put("branchId", branchId);
        envelope.put("eventId", eventId);
        envelope.put("orderId", orderId);
        envelope.put("batchId", batchId);
        envelope.put("ticketId", ticketId);
        envelope.put("prepAreaId", prepAreaId);
        envelope.put("orderType", orderType);
        envelope.put("queueNo", queueNo);
        envelope.put("businessDate", businessDate);
        envelope.put("parts", parts);
        envelope.put("items", items);
        envelope.put("committedAt", committedAt);

        String payloadHash;
        try {
            payloadHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(objectMapper.writeValueAsBytes(envelope)));
        } catch (Exception failure) {
            throw new ReceiptFailure(400, "INVALID_RECEIPT");
        }

        var existingInbox = inboxRepository.findByEventId(eventId);
        if (existingInbox.isPresent()) {
            String storedHash = existingInbox.get().getPayloadHash();
            if (storedHash == null || !storedHash.matches("[a-f0-9]{64}")) {
                throw new ReceiptFailure(409, "LEGACY_REPLAY_RECONCILIATION_REQUIRED");
            }
            if (!MessageDigest.isEqual(storedHash.getBytes(StandardCharsets.US_ASCII), payloadHash.getBytes(StandardCharsets.US_ASCII))) {
                throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
            }
            return new DurableAck(eventId, true);
        }

        Map<UUID, ItemDto> itemMap = new HashMap<>();
        if (items != null) {
            for (var item : items) {
                if (item == null || item.orderItemId() == null || itemMap.putIfAbsent(item.orderItemId(), item) != null) {
                    throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
                }
            }
        }

        boolean serviceReceipt = SecurityContextHolder.getContext().getAuthentication() != null
                && SecurityContextHolder.getContext().getAuthentication().getPrincipal() instanceof OrderRoutingSecurityConfig.ServicePrincipal;

        PrepArea prepArea = prepAreaRepository.findByIdAndBranchId(prepAreaId, branchId)
                .filter(area -> tenantId.equals(area.getTenantId()) && branchId.equals(area.getBranchId()) && area.isActive())
                .orElseGet(() -> {
                    if (serviceReceipt) {
                        throw new ReceiptFailure(409, "ROUTING_NOT_CONFIGURED");
                    }
                    if (prepAreaMappingService != null && items != null) {
                        for (var item : items) {
                            if (item.quote() instanceof Map<?, ?> qMap) {
                                UUID prodId = parseUuid(qMap.get("productId"));
                                UUID catId = parseUuid(qMap.get("categoryId"));
                                if (prodId != null || catId != null) {
                                    try {
                                        return prepAreaMappingService.resolvePrepArea(branchId, prodId, catId);
                                    } catch (Exception ignored) {}
                                }
                            }
                        }
                    }
                    return prepAreaRepository.findByBranchIdAndIsDefaultTrueAndIsActiveTrue(branchId)
                            .orElseGet(() -> prepAreaRepository.findByBranchIdAndIsActiveTrue(branchId).stream()
                                    .findFirst()
                                    .orElseThrow(() -> new ReceiptFailure(409, "ROUTING_NOT_CONFIGURED")));
                });

        var partIds = new HashSet<UUID>();
        if (parts == null || parts.isEmpty() || items == null || items.isEmpty()) {
            throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
        }
        if ("TAKEAWAY".equals(orderType) && (schemaVersion == 2 && !"TAKEAWAY".equals(advertisedOrderType))) {
            throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
        }
        if (parts != null) {
            for (var part : parts) {
                if (part == null || part.partId() == null || !partIds.add(part.partId()) || !ticketId.equals(part.ticketId())
                        || part.quantity() < 1 || !itemMap.containsKey(part.orderItemId())) {
                    throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
                }
                if ((serviceReceipt || part.prepAreaId() != null) && !prepAreaId.equals(part.prepAreaId())) {
                    throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
                }
                Object quote = itemMap.get(part.orderItemId()).quote();
                if (quote instanceof Map<?, ?> values && values.containsKey("prepAreaId")
                        && !prepAreaId.toString().equals(String.valueOf(values.get("prepAreaId")))) {
                    throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
                }
            }
        }

        KitchenOrderType resolvedOrderType = "TAKEAWAY".equalsIgnoreCase(orderType)
                ? KitchenOrderType.TAKEAWAY
                : KitchenOrderType.DINE_IN;

        String shortId = ticketId.toString().substring(0, 6).toUpperCase();
        String ticketNumber = (resolvedOrderType == KitchenOrderType.TAKEAWAY && queueNo != null)
                ? "#M-" + queueNo
                : "#B-" + shortId;
        String resolvedOrderCode = (orderCode != null && !orderCode.isBlank())
                ? orderCode
                : "ORD-" + orderId.toString().substring(0, 8).toUpperCase();
        String resolvedTableName = (tableName != null && !tableName.isBlank())
                ? tableName
                : (tableId != null ? "Bàn " + tableId.toString().substring(0, 6).toUpperCase() : null);

        Instant now = Instant.now();
        boolean kdsOnline = stationHealthService == null
                || stationHealthService.isStationOnline(tenantId, branchId, prepArea.getId());
        boolean triggerFallbackPrint = !kdsOnline;

        KitchenTicket ticket = KitchenTicket.builder()
                .id(ticketId)
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(orderId)
                .orderCode(resolvedOrderCode)
                .batchId(batchId)
                .prepArea(prepArea)
                .eventId(eventId)
                .ticketNumber(ticketNumber)
                .orderType(resolvedOrderType)
                .tableId(tableId)
                .tableName(resolvedTableName)
                .queueNo(queueNo)
                .businessDate(businessDate)
                .status(KitchenTicketStatus.QUEUED)
                .warningThresholdMinutes(15)
                .sequenceNo(System.currentTimeMillis())
                .fallbackPrintTriggered(triggerFallbackPrint)
                .receivedAt(now)
                .build();

        if (parts != null) {
            for (var part : parts) {
                var item = itemMap.get(part.orderItemId());
                String note = item != null ? item.note() : null;
                String itemName = null;
                String variantName = null;
                String optionsSummary = null;
                String optionsJson = null;
                UUID variantId = null;

                if (item != null && item.quote() instanceof Map<?, ?> qMap) {
                    Object pName = qMap.get("productName");
                    if (pName != null && !pName.toString().isBlank()) {
                        itemName = pName.toString();
                    }
                    Object vName = qMap.get("variantName");
                    if (vName != null && !vName.toString().isBlank()) {
                        variantName = vName.toString();
                    }
                    Object vId = qMap.get("variantId");
                    if (vId != null) {
                        try {
                            variantId = UUID.fromString(vId.toString());
                        } catch (IllegalArgumentException ignored) {}
                        if (itemName == null) {
                            itemName = "Món " + vId.toString().substring(0, 8);
                        }
                    }
                    Object rawOptions = qMap.get("options");
                    if (rawOptions instanceof Collection<?> optCol && !optCol.isEmpty()) {
                        try {
                            optionsJson = objectMapper.writeValueAsString(rawOptions);
                        } catch (Exception ignored) {}
                        List<String> labels = new ArrayList<>();
                        for (Object opt : optCol) {
                            if (opt instanceof Map<?, ?> oMap) {
                                Object optName = oMap.get("optionName");
                                Object grpName = oMap.get("optionGroupName");
                                if (optName != null && !optName.toString().isBlank()) {
                                    if (grpName != null && !grpName.toString().isBlank()) {
                                        labels.add(grpName + ": " + optName);
                                    } else {
                                        labels.add(optName.toString());
                                    }
                                }
                            }
                        }
                        if (!labels.isEmpty()) {
                            optionsSummary = String.join(", ", labels);
                        }
                    }
                }
                String resolvedName = itemName != null ? itemName : "Món #" + part.orderItemId().toString().substring(0, 8);
                String refsJson = null;
                try {
                    if (part.references() != null) {
                        refsJson = objectMapper.writeValueAsString(part.references());
                    }
                } catch (Exception ignored) {}

                KitchenTicketItem ticketItem = KitchenTicketItem.builder()
                        .ticket(ticket)
                        .tenantId(tenantId)
                        .branchId(branchId)
                        .orderId(orderId)
                        .partId(part.partId())
                        .orderItemId(part.orderItemId())
                        .variantId(variantId)
                        .variantName(variantName)
                        .quantity(part.quantity())
                        .productName(resolvedName)
                        .optionsSummary(optionsSummary)
                        .optionsJson(optionsJson)
                        .status(KitchenItemStatus.QUEUED)
                        .note(note)
                        .referencesJson(refsJson)
                        .receivedAt(now)
                        .build();

                ticket.getItems().add(ticketItem);
            }
        }

        KitchenTicket savedTicket = ticketRepository.save(ticket);
        KitchenTicket effectiveTicket = savedTicket != null ? savedTicket : ticket;

        KitchenInbox inbox = KitchenInbox.builder()
                .eventId(eventId)
                .orderId(orderId)
                .batchId(batchId)
                .ticketId(ticketId)
                .payloadHash(payloadHash)
                .build();

        inboxRepository.save(inbox);

        if (eventPublisher != null) {
            KitchenTicketResponse ticketSnapshot = ticketMapper != null ? ticketMapper.toResponse(effectiveTicket) : null;
            Runnable publishAction = () -> {
                eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                        .eventType("NEW_TICKET")
                        .tenantId(tenantId)
                        .branchId(branchId)
                        .orderId(orderId)
                        .orderCode(resolvedOrderCode)
                        .ticketId(ticketId)
                        .prepAreaId(prepArea.getId())
                        .orderType(resolvedOrderType.name())
                        .tableName(resolvedTableName)
                        .queueNo(queueNo)
                        .status(KitchenTicketStatus.QUEUED.name())
                        .sequenceNo(effectiveTicket.getSequenceNo())
                        .fallbackPrintRequired(triggerFallbackPrint)
                        .ticket(ticketSnapshot)
                        .hasSoundAlert(true)
                        .callCustomer(false)
                        .message("Phiếu chế biến mới " + ticketNumber + " vừa được gửi đến " + prepArea.getAreaName() + "!")
                        .build());

                if (triggerFallbackPrint) {
                    eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                            .eventType("KDS_FALLBACK_PRINT_REQUIRED")
                            .tenantId(tenantId)
                            .branchId(branchId)
                            .orderId(orderId)
                            .orderCode(resolvedOrderCode)
                            .ticketId(ticketId)
                            .prepAreaId(prepArea.getId())
                            .orderType(resolvedOrderType.name())
                            .tableName(resolvedTableName)
                            .queueNo(queueNo)
                            .fallbackPrintRequired(true)
                            .ticket(ticketSnapshot)
                            .hasSoundAlert(true)
                            .message("KDS khu vực " + prepArea.getAreaName() + " đang mất kết nối — kích hoạt in phiếu bếp dự phòng!")
                            .build());
                }
            };

            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        publishAction.run();
                    }
                });
            }
        }

        log.info("[KITCHEN TICKET COMMITTED] Ticket {} received for order {}, prepArea {}, kdsOnline={}, fallbackPrint={}",
                ticketId, orderId, prepArea.getId(), kdsOnline, triggerFallbackPrint);

        return new DurableAck(eventId, true);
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

    private UUID parseUuid(Object value) {
        if (value == null) return null;
        if (value instanceof UUID u) return u;
        try {
            return UUID.fromString(value.toString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private void validateSecret(String supplied) {
        if (orderSecret == null || orderSecret.isBlank() || supplied == null || supplied.isBlank()
                || orderSecret.equals(gatewaySecret)
                || !MessageDigest.isEqual(orderSecret.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new UnauthorizedException("Invalid internal secret");
        }
    }
}
