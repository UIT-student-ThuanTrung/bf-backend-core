package com.bf.kitchen.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.kitchen.entity.KitchenInbox;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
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
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/internal/kitchen")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Kitchen Receiver", description = "Internal APIs for order-service to deliver kitchen tickets with durable ACK")
public class InternalKitchenReceiverController {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PartDto(UUID partId, UUID orderItemId, UUID ticketId, int quantity, Object references, Instant committedAt) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ItemDto(UUID orderItemId, Object quote, int quantity, String note, String progress, Instant addedAt) {}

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
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Value("${kitchen.order-secret:${security.internal.secret-key:kitchen-internal-secret}}")
    private String orderSecret;

    @Operation(summary = "Receive dine-in ticket batch (Internal)")
    @PostMapping(value = "/receive", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    public ResponseEntity<ApiResponse<DurableAck>> receive(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody KitchenEventDto event) {

        validateSecret(internalSecret);
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }

        return ResponseEntity.ok(ApiResponse.success(processTicket(
                event.eventId(), event.orderId(), event.batchId(), event.ticketId(),
                event.prepAreaId(), "DINE_IN", null, null,
                tenantId, branchId, event.parts(), event.items()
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

        validateSecret(internalSecret);
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }

        return ResponseEntity.ok(ApiResponse.success(processTicket(
                event.eventId(), event.orderId(), event.batchId(), event.ticketId(),
                event.prepAreaId(), "TAKEAWAY", event.queueNo(), event.businessDate(),
                tenantId, branchId, event.parts(), event.items()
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
                    item.setStatus("CANCELLED");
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
            UUID tenantId, UUID branchId, List<PartDto> parts, List<ItemDto> items) {

        var existingInbox = inboxRepository.findByEventId(eventId);
        if (existingInbox.isPresent()) {
            log.info("[KITCHEN INBOX DEDUP] Returning durable ACK for existing eventId={}", eventId);
            return new DurableAck(eventId, true);
        }

        Map<UUID, ItemDto> itemMap = new HashMap<>();
        if (items != null) {
            for (var item : items) {
                if (item.orderItemId() != null) {
                    itemMap.put(item.orderItemId(), item);
                }
            }
        }

        KitchenTicket ticket = KitchenTicket.builder()
                .ticketId(ticketId)
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(orderId)
                .batchId(batchId)
                .prepAreaId(prepAreaId)
                .orderType(orderType)
                .queueNo(queueNo)
                .businessDate(businessDate)
                .status("QUEUED")
                .build();

        if (parts != null) {
            for (var part : parts) {
                var item = itemMap.get(part.orderItemId());
                String note = item != null ? item.note() : null;
                String itemName = null;
                if (item != null && item.quote() != null) {
                    if (item.quote() instanceof Map<?, ?> qMap) {
                        Object vId = qMap.get("variantId");
                        if (vId != null) {
                            itemName = "Món " + vId.toString().substring(0, 8);
                        }
                    }
                }
                String refsJson = null;
                try {
                    if (part.references() != null) {
                        refsJson = objectMapper.writeValueAsString(part.references());
                    }
                } catch (Exception ignored) {}

                KitchenTicketItem ticketItem = KitchenTicketItem.builder()
                        .ticket(ticket)
                        .tenantId(tenantId)
                        .partId(part.partId())
                        .orderItemId(part.orderItemId())
                        .quantity(part.quantity())
                        .itemName(itemName != null ? itemName : "Món #" + part.orderItemId().toString().substring(0, 8))
                        .status("QUEUED")
                        .note(note)
                        .referencesJson(refsJson)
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
                .payloadHash(Integer.toHexString(Objects.hash(eventId, orderId, ticketId)))
                .build();

        inboxRepository.save(inbox);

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
