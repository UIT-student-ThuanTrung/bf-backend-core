package com.bf.kitchen.service;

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
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** One local receipt transaction for the existing dine-in and takeaway transports. */
@Service
@Slf4j
public class KitchenTicketReceiveService {
    public enum Admission {
        SERVICE,
        LEGACY
    }

    public record ReceivePart(
            UUID partId,
            UUID orderItemId,
            UUID ticketId,
            int quantity,
            Object references,
            Instant committedAt,
            UUID prepAreaId) {}

    public record ReceiveItem(
            UUID orderItemId,
            Object quote,
            int quantity,
            String note,
            String progress,
            Instant addedAt,
            String status,
            UUID createdBy,
            Instant createdAt) {}

    public record ReceiveCommand(
            UUID eventId,
            UUID orderId,
            UUID batchId,
            UUID ticketId,
            UUID prepAreaId,
            String orderType,
            UUID tableId,
            String tableName,
            String queueNo,
            LocalDate businessDate,
            String orderCode,
            UUID tenantId,
            UUID branchId,
            List<ReceivePart> parts,
            List<ReceiveItem> items,
            Instant committedAt,
            int schemaVersion,
            String advertisedOrderType,
            Admission admission) {}

    public record Receipt(UUID eventId, boolean durable) {}

    public enum Rejection {
        INVALID_RECEIPT,
        EVENT_CONTENT_CONFLICT,
        LEGACY_REPLAY_RECONCILIATION_REQUIRED,
        ROUTING_NOT_CONFIGURED
    }

    public static final class ReceiveRejected extends RuntimeException {
        private final Rejection reason;

        public ReceiveRejected(Rejection reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Rejection reason() {
            return reason;
        }
    }

    private ConfirmedTicketPrinting printing;

    @Autowired(required = false)
    void configurePrinting(ConfirmedTicketPrinting printing) {
        this.printing = printing;
    }

    private final KitchenTicketRepository ticketRepository;
    private final KitchenInboxRepository inboxRepository;
    private final PrepAreaRepository prepAreaRepository;
    private final KitchenEventPublisher eventPublisher;
    private final KitchenTicketMapper ticketMapper;
    private final KdsStationHealthService stationHealthService;
    private final PrepAreaMappingService prepAreaMappingService;
    private final ObjectMapper objectMapper =
            new ObjectMapper()
                    .findAndRegisterModules()
                    .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
                    .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false);

    public KitchenTicketReceiveService(
            KitchenTicketRepository ticketRepository,
            KitchenInboxRepository inboxRepository,
            PrepAreaRepository prepAreaRepository,
            KitchenEventPublisher eventPublisher,
            @Autowired(required = false) KitchenTicketMapper ticketMapper,
            @Autowired(required = false) KdsStationHealthService stationHealthService,
            @Autowired(required = false) PrepAreaMappingService prepAreaMappingService) {
        this.ticketRepository = ticketRepository;
        this.inboxRepository = inboxRepository;
        this.prepAreaRepository = prepAreaRepository;
        this.eventPublisher = eventPublisher;
        this.ticketMapper = ticketMapper != null ? ticketMapper : new KitchenTicketMapper();
        this.stationHealthService = stationHealthService;
        this.prepAreaMappingService = prepAreaMappingService;
    }

    @Transactional
    public Receipt receive(ReceiveCommand command) {
        return receive(command, "KDS");
    }

    @Transactional
    public Receipt receive(ReceiveCommand command, String serviceMode) {
        if (!List.of("KDS", "MANUAL", "PRINTER").contains(serviceMode)
                || (!"KDS".equals(serviceMode) && command.admission() != Admission.SERVICE)) {
            throw new IllegalArgumentException("Invalid kitchen service mode");
        }
        UUID eventId = command.eventId();
        long lockKey = eventId.getMostSignificantBits() ^ eventId.getLeastSignificantBits();
        // The inbox row might not exist yet when two deliveries arrive together.
        inboxRepository.acquireReceiptLock(lockKey);

        var orderId = command.orderId();
        var batchId = command.batchId();
        var ticketId = command.ticketId();
        var prepAreaId = command.prepAreaId();
        var orderType = command.orderType();
        var tableId = command.tableId();
        var tableName = command.tableName();
        var queueNo = command.queueNo();
        var businessDate = command.businessDate();
        var orderCode = command.orderCode();
        var tenantId = command.tenantId();
        var branchId = command.branchId();
        var parts = command.parts();
        var items = command.items();
        var committedAt = command.committedAt();
        var schemaVersion = command.schemaVersion();
        var advertisedOrderType = command.advertisedOrderType();

        var envelope = new TreeMap<String, Object>();
        envelope.put("domain", "BF_KITCHEN_RECEIPT_V2");
        envelope.put(
                "action",
                "TAKEAWAY".equals(orderType)
                        ? "KITCHEN_TICKET_RECEIVE_TAKEAWAY"
                        : "KITCHEN_TICKET_RECEIVE_DINE_IN");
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
        envelope.put("tableId", tableId);
        envelope.put("tableName", tableName);
        envelope.put("orderCode", orderCode);
        envelope.put("queueNo", queueNo);
        envelope.put("businessDate", businessDate);
        envelope.put("parts", parts);
        envelope.put("items", items);
        envelope.put("committedAt", committedAt);

        String payloadHash;
        try {
            payloadHash =
                    "v2:"
                            + Base64.getUrlEncoder()
                                    .withoutPadding()
                                    .encodeToString(
                                            MessageDigest.getInstance("SHA-256")
                                                    .digest(
                                                            objectMapper.writeValueAsBytes(
                                                                    envelope)));
        } catch (Exception failure) {
            throw new ReceiveRejected(Rejection.INVALID_RECEIPT);
        }

        var existingInbox = inboxRepository.findByEventId(eventId);
        if (existingInbox.isPresent()) {
            String storedHash = existingInbox.get().getPayloadHash();
            if (!isCurrentReceiptProof(storedHash)) {
                throw new ReceiveRejected(Rejection.LEGACY_REPLAY_RECONCILIATION_REQUIRED);
            }
            if (!MessageDigest.isEqual(
                    storedHash.getBytes(StandardCharsets.US_ASCII),
                    payloadHash.getBytes(StandardCharsets.US_ASCII))) {
                throw new ReceiveRejected(Rejection.EVENT_CONTENT_CONFLICT);
            }
            return new Receipt(eventId, true);
        }

        Map<UUID, ReceiveItem> itemMap = new HashMap<>();
        if (items != null) {
            for (var item : items) {
                if (item == null
                        || item.orderItemId() == null
                        || itemMap.putIfAbsent(item.orderItemId(), item) != null) {
                    throw new ReceiveRejected(Rejection.EVENT_CONTENT_CONFLICT);
                }
            }
        }

        boolean serviceReceipt = command.admission() == Admission.SERVICE;

        PrepArea prepArea =
                prepAreaRepository
                        .findByIdAndBranchId(prepAreaId, branchId)
                        .filter(
                                area ->
                                        tenantId.equals(area.getTenantId())
                                                && branchId.equals(area.getBranchId())
                                                && area.isActive())
                        .orElseGet(
                                () -> {
                                    if (serviceReceipt) {
                                        throw new ReceiveRejected(Rejection.ROUTING_NOT_CONFIGURED);
                                    }
                                    if (prepAreaMappingService != null && items != null) {
                                        for (var item : items) {
                                            if (item.quote() instanceof Map<?, ?> qMap) {
                                                UUID prodId = parseUuid(qMap.get("productId"));
                                                UUID catId = parseUuid(qMap.get("categoryId"));
                                                if (prodId != null || catId != null) {
                                                    try {
                                                        return prepAreaMappingService
                                                                .resolvePrepArea(
                                                                        branchId, prodId, catId);
                                                    } catch (Exception ignored) {
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    return prepAreaRepository
                                            .findByBranchIdAndIsDefaultTrueAndIsActiveTrue(branchId)
                                            .orElseGet(
                                                    () ->
                                                            prepAreaRepository
                                                                    .findByBranchIdAndIsActiveTrue(
                                                                            branchId)
                                                                    .stream()
                                                                    .findFirst()
                                                                    .orElseThrow(
                                                                            () ->
                                                                                    new ReceiveRejected(
                                                                                            Rejection
                                                                                                    .ROUTING_NOT_CONFIGURED)));
                                });

        var partIds = new HashSet<UUID>();
        if (parts == null || parts.isEmpty() || items == null || items.isEmpty()) {
            throw new ReceiveRejected(Rejection.EVENT_CONTENT_CONFLICT);
        }
        if ("TAKEAWAY".equals(orderType)
                && (schemaVersion == 2 && !"TAKEAWAY".equals(advertisedOrderType))) {
            throw new ReceiveRejected(Rejection.EVENT_CONTENT_CONFLICT);
        }
        if (parts != null) {
            for (var part : parts) {
                if (part == null
                        || part.partId() == null
                        || !partIds.add(part.partId())
                        || !ticketId.equals(part.ticketId())
                        || part.quantity() < 1
                        || !itemMap.containsKey(part.orderItemId())) {
                    throw new ReceiveRejected(Rejection.EVENT_CONTENT_CONFLICT);
                }
                if ((serviceReceipt || part.prepAreaId() != null)
                        && !prepAreaId.equals(part.prepAreaId())) {
                    throw new ReceiveRejected(Rejection.EVENT_CONTENT_CONFLICT);
                }
                Object quote = itemMap.get(part.orderItemId()).quote();
                if (quote instanceof Map<?, ?> values
                        && values.containsKey("prepAreaId")
                        && !prepAreaId
                                .toString()
                                .equals(String.valueOf(values.get("prepAreaId")))) {
                    throw new ReceiveRejected(Rejection.EVENT_CONTENT_CONFLICT);
                }
            }
        }

        KitchenOrderType resolvedOrderType =
                "TAKEAWAY".equalsIgnoreCase(orderType)
                        ? KitchenOrderType.TAKEAWAY
                        : KitchenOrderType.DINE_IN;

        String shortId = ticketId.toString().substring(0, 6).toUpperCase();
        String ticketNumber =
                (resolvedOrderType == KitchenOrderType.TAKEAWAY && queueNo != null)
                        ? "#M-" + queueNo
                        : "#B-" + shortId;
        String resolvedOrderCode =
                (orderCode != null && !orderCode.isBlank())
                        ? orderCode
                        : "ORD-" + orderId.toString().substring(0, 8).toUpperCase();
        String resolvedTableName =
                (tableName != null && !tableName.isBlank())
                        ? tableName
                        : (tableId != null
                                ? "Bàn " + tableId.toString().substring(0, 6).toUpperCase()
                                : null);

        Instant now = Instant.now();
        boolean kdsOnline =
                stationHealthService == null
                        || stationHealthService.isStationOnline(
                                tenantId, branchId, prepArea.getId());
        boolean triggerFallbackPrint = !kdsOnline;

        KitchenTicket ticket =
                KitchenTicket.builder()
                        .id(ticketId)
                        .tenantId(tenantId)
                        .branchId(branchId)
                        .orderId(orderId)
                        .orderCode(resolvedOrderCode)
                        .batchId(batchId)
                        .serviceMode(serviceMode)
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
                        } catch (IllegalArgumentException ignored) {
                        }
                        if (itemName == null) {
                            itemName = "Món " + vId.toString().substring(0, 8);
                        }
                    }
                    Object rawOptions = qMap.get("options");
                    if (rawOptions instanceof Collection<?> optCol && !optCol.isEmpty()) {
                        try {
                            optionsJson = objectMapper.writeValueAsString(rawOptions);
                        } catch (Exception ignored) {
                        }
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
                String resolvedName =
                        itemName != null
                                ? itemName
                                : "Món #" + part.orderItemId().toString().substring(0, 8);
                String refsJson = null;
                try {
                    if (part.references() != null) {
                        refsJson = objectMapper.writeValueAsString(part.references());
                    }
                } catch (Exception ignored) {
                }

                KitchenTicketItem ticketItem =
                        KitchenTicketItem.builder()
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

        KitchenInbox inbox =
                KitchenInbox.builder()
                        .eventId(eventId)
                        .orderId(orderId)
                        .batchId(batchId)
                        .ticketId(ticketId)
                        .payloadHash(payloadHash)
                        .build();

        inboxRepository.save(inbox);

        if (!"MANUAL".equals(serviceMode) && printing != null && TransactionSynchronizationManager.isActualTransactionActive()) {
            UUID areaId = prepArea.getId();
            KitchenEventPublisher.afterCommit(
                    () -> printing.enqueue(tenantId, branchId, areaId, ticketId));
        }

        if (eventPublisher != null) {
            KitchenTicketResponse ticketSnapshot =
                    ticketMapper != null ? ticketMapper.toResponse(effectiveTicket) : null;
            Runnable publishAction =
                    () -> {
                        eventPublisher.publishEvent(
                                KitchenRealtimeEvent.builder()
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
                                        .message(
                                                "Phiếu chế biến mới "
                                                        + ticketNumber
                                                        + " vừa được gửi đến "
                                                        + prepArea.getAreaName()
                                                        + "!")
                                        .build());

                        if (triggerFallbackPrint) {
                            eventPublisher.publishEvent(
                                    KitchenRealtimeEvent.builder()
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
                                            .message(
                                                    "KDS khu vực "
                                                            + prepArea.getAreaName()
                                                            + " đang mất kết nối — kích hoạt in"
                                                            + " phiếu bếp dự phòng!")
                                            .build());
                        }
                    };

            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                KitchenEventPublisher.afterCommit(publishAction);
            }
        }

        log.info(
                "[KITCHEN TICKET COMMITTED] Ticket {} received for order {}, prepArea {},"
                        + " kdsOnline={}, fallbackPrint={}",
                ticketId,
                orderId,
                prepArea.getId(),
                kdsOnline,
                triggerFallbackPrint);

        return new Receipt(eventId, true);
    }

    private static boolean isCurrentReceiptProof(String proof) {
        if (proof == null || !proof.matches("v2:[A-Za-z0-9_-]{43}")) {
            return false;
        }
        try {
            byte[] digest = Base64.getUrlDecoder().decode(proof.substring(3));
            return digest.length == 32
                    && proof.equals(
                            "v2:" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest));
        } catch (IllegalArgumentException invalidProof) {
            return false;
        }
    }

    private UUID parseUuid(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof UUID u) {
            return u;
        }
        try {
            return UUID.fromString(value.toString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
