package com.bf.kitchen.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.exception.UnauthorizedException;
import com.bf.kitchen.entity.KitchenInbox;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenOrderType;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.security.OrderRoutingSecurityConfig;
import com.fasterxml.jackson.databind.SerializationFeature;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.HexFormat;
import java.util.TreeMap;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Kitchen Receiver", description = "Internal APIs for order-service to deliver kitchen tickets with durable ACK")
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
            List<PartDto> parts,
            List<ItemDto> items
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
            List<PartDto> parts,
            List<ItemDto> items,
            String orderType,
            String queueNo,
            LocalDate businessDate
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CancelKitchenItemDto(
            @NotNull UUID eventId,
            @NotNull UUID orderId,
            @NotNull UUID orderItemId,
            String reason
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MoveTableKitchenDto(
            @NotNull UUID eventId,
            @NotNull UUID orderId,
            UUID oldTableId,
            @NotNull UUID newTableId
    ) {}

    public record DurableAck(UUID eventId, boolean durable) {}

    private final KitchenTicketRepository ticketRepository;
    private final KitchenInboxRepository inboxRepository;
    private final PrepAreaRepository prepAreaRepository;
    private final KitchenEventPublisher eventPublisher;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
            .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false);
    private final JdbcTemplate receiptJdbc;

    public static final class ReceiptFailure extends RuntimeException {
        final int status;
        final String code;
        ReceiptFailure(int status, String code) { super(code); this.status = status; this.code = code; }
    }

    @ExceptionHandler(ReceiptFailure.class)
    ResponseEntity<ApiResponse<Void>> receiptFailure(ReceiptFailure failure) {
        return ResponseEntity.status(failure.status).body(ApiResponse.error(failure.status,"Receipt rejected",Map.of("errorCode",failure.code)));
    }

    private void validateCaller(String supplied, String action) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof OrderRoutingSecurityConfig.ServicePrincipal) {
            OrderRoutingSecurityConfig.require(action);
        } else {
            validateSecret(supplied);
        }
    }


    @Value("${kitchen.order-secret:kitchen-internal-secret}")
    private String orderSecret;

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
                event.prepAreaId(), "DINE_IN", null, null,
                tenantId, branchId, event.parts(), event.items(), event.committedAt(), 0, "DINE_IN"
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
                event.prepAreaId(), "TAKEAWAY", event.queueNo(), event.businessDate(),
                tenantId, branchId, event.parts(), event.items(), event.committedAt(), event.schemaVersion(), event.orderType()
        )));
    }

    @Operation(summary = "Cancel kitchen ticket item (Internal)")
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

        var tickets = ticketRepository.findByTenantIdAndBranchIdAndOrderId(tenantId, branchId, event.orderId());
        for (var ticket : tickets) {
            boolean modified = false;
            for (var item : ticket.getItems()) {
                if (event.orderItemId().equals(item.getOrderItemId())) {
                    item.setStatus(KitchenItemStatus.CANCELLED);
                    modified = true;
                }
            }
            if (modified) {
                ticket.updateStatusFromItems();
                ticketRepository.save(ticket);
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

        return ResponseEntity.ok(ApiResponse.success(new DurableAck(event.eventId(), true)));
    }

    private DurableAck processTicket(
            UUID eventId, UUID orderId, UUID batchId, UUID ticketId, UUID prepAreaId,
            String orderType, String queueNo, LocalDate businessDate,
            UUID tenantId, UUID branchId, List<PartDto> parts, List<ItemDto> items, Instant committedAt,
            int schemaVersion, String advertisedOrderType) {

        // Serialize the absent-row race in this PostgreSQL transaction without changing schema.
        receiptJdbc.queryForObject("select pg_advisory_xact_lock(?)", Object.class,
                eventId.getMostSignificantBits() ^ eventId.getLeastSignificantBits());
        var envelope = new TreeMap<String, Object>();
        envelope.put("domain", "BF_KITCHEN_RECEIPT_V1");
        envelope.put("action", "TAKEAWAY".equals(orderType) ? "KITCHEN_TICKET_RECEIVE_TAKEAWAY" : "KITCHEN_TICKET_RECEIVE_DINE_IN");
        envelope.put("schemaVersion", schemaVersion); envelope.put("advertisedOrderType", advertisedOrderType);
        envelope.put("tenantId", tenantId); envelope.put("branchId", branchId);
        envelope.put("eventId", eventId); envelope.put("orderId", orderId); envelope.put("batchId", batchId);
        envelope.put("ticketId", ticketId); envelope.put("prepAreaId", prepAreaId);
        envelope.put("orderType", orderType); envelope.put("queueNo", queueNo); envelope.put("businessDate", businessDate);
        envelope.put("parts", parts); envelope.put("items", items); envelope.put("committedAt", committedAt);
        String payloadHash;
        try {
            payloadHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(objectMapper.writeValueAsBytes(envelope)));
        } catch (Exception failure) { throw new ReceiptFailure(400, "INVALID_RECEIPT"); }
        var existingInbox = inboxRepository.findByEventId(eventId);
        if (existingInbox.isPresent()) {
            String storedHash = existingInbox.get().getPayloadHash();
            if (storedHash == null || !storedHash.matches("[a-f0-9]{64}"))
                throw new ReceiptFailure(409, "LEGACY_REPLAY_RECONCILIATION_REQUIRED");
            if (!MessageDigest.isEqual(storedHash.getBytes(StandardCharsets.US_ASCII), payloadHash.getBytes(StandardCharsets.US_ASCII)))
                throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
            return new DurableAck(eventId, true);
        }

        Map<UUID, ItemDto> itemMap = new HashMap<>();
        if (items != null) {
            for (var item : items) {
                if (item == null || item.orderItemId() == null || itemMap.putIfAbsent(item.orderItemId(), item) != null)
                    throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
            }
        }

        PrepArea prepArea = prepAreaRepository.findByIdAndBranchId(prepAreaId, branchId)
                .filter(area -> tenantId.equals(area.getTenantId()) && branchId.equals(area.getBranchId()) && area.isActive())
                .orElseThrow(() -> new ReceiptFailure(409, "ROUTING_NOT_CONFIGURED"));
        var partIds = new HashSet<UUID>();
        boolean serviceReceipt = SecurityContextHolder.getContext().getAuthentication() != null
                && SecurityContextHolder.getContext().getAuthentication().getPrincipal() instanceof OrderRoutingSecurityConfig.ServicePrincipal;
        if (parts == null || parts.isEmpty() || items == null || items.isEmpty())
            throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
        if ("TAKEAWAY".equals(orderType) && (schemaVersion != 2 || !"TAKEAWAY".equals(advertisedOrderType)))
            throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
        if (parts != null) for (var part : parts) {
            if (part == null || part.partId() == null || !partIds.add(part.partId()) || !ticketId.equals(part.ticketId())
                    || part.quantity() < 1 || !itemMap.containsKey(part.orderItemId()))
                throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
            if ((serviceReceipt || part.prepAreaId() != null) && !prepAreaId.equals(part.prepAreaId()))
                throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
            Object quote = itemMap.get(part.orderItemId()).quote();
            if (!(quote instanceof Map<?, ?> values) || !prepAreaId.toString().equals(String.valueOf(values.get("prepAreaId"))))
                throw new ReceiptFailure(409, "EVENT_CONTENT_CONFLICT");
        }

        KitchenOrderType resolvedOrderType = "TAKEAWAY".equalsIgnoreCase(orderType)
                ? KitchenOrderType.TAKEAWAY
                : KitchenOrderType.DINE_IN;

        String shortId = ticketId.toString().substring(0, 6).toUpperCase();
        String ticketNumber = (resolvedOrderType == KitchenOrderType.TAKEAWAY && queueNo != null)
                ? "#M-" + queueNo
                : "#B-" + shortId;

        Instant now = Instant.now();

        KitchenTicket ticket = KitchenTicket.builder()
                .id(ticketId)
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(orderId)
                .batchId(batchId)
                .prepArea(prepArea)
                .eventId(eventId)
                .ticketNumber(ticketNumber)
                .orderType(resolvedOrderType)
                .queueNo(queueNo)
                .businessDate(businessDate)
                .status(KitchenTicketStatus.QUEUED)
                .warningThresholdMinutes(15)
                .receivedAt(now)
                .build();

        if (parts != null) {
            for (var part : parts) {
                var item = itemMap.get(part.orderItemId());
                String note = item != null ? item.note() : null;
                String itemName = null;
                UUID variantId = null;
                if (item != null && item.quote() != null) {
                    if (item.quote() instanceof Map<?, ?> qMap) {
                        Object pName = qMap.get("productName");
                        if (pName != null && !pName.toString().isBlank()) {
                            itemName = pName.toString();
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
                        .quantity(part.quantity())
                        .productName(resolvedName)
                        .status(KitchenItemStatus.QUEUED)
                        .note(note)
                        .referencesJson(refsJson)
                        .receivedAt(now)
                        .build();

                ticket.getItems().add(ticketItem);
            }
        }

        ticketRepository.save(ticket);

        KitchenInbox inbox = KitchenInbox.builder()
                .eventId(eventId)
                .orderId(orderId)
                .batchId(batchId)
                .ticketId(ticketId)
                .payloadHash(payloadHash)
                .build();

        inboxRepository.save(inbox);

        if (eventPublisher != null && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
            eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                    .eventType("NEW_TICKET")
                    .tenantId(tenantId)
                    .branchId(branchId)
                    .orderId(orderId)
                    .ticketId(ticketId)
                    .prepAreaId(prepArea.getId())
                    .orderType(resolvedOrderType.name())
                    .queueNo(queueNo)
                    .status(KitchenTicketStatus.QUEUED.name())
                    .hasSoundAlert(true)
                    .callCustomer(false)
                    .message("Phiếu chế biến mới " + ticketNumber + " vừa được gửi đến KDS!")
                    .build());
                }
            });
        }

        log.info("[KITCHEN TICKET COMMITTED] Ticket {} received and committed for order {}, prepArea {}",
                ticketId, orderId, prepAreaId);

        return new DurableAck(eventId, true);
    }

    private void validateSecret(String supplied) {
        if (orderSecret != null && !orderSecret.isBlank()) {
            if (supplied == null || !MessageDigest.isEqual(orderSecret.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
                throw new UnauthorizedException("Invalid internal secret");
            }
        }
    }
}
