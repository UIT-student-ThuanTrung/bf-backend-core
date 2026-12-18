package com.bf.kitchen.service.impl;

import com.bf.kitchen.dto.request.CancelKitchenItemDto;
import com.bf.kitchen.dto.response.PreparationFacts;
import com.bf.kitchen.dto.request.ModifyKitchenItemDto;
import com.bf.kitchen.dto.request.MoveTableKitchenDto;
import com.bf.kitchen.entity.KitchenInbox;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.service.KitchenTicketUpdateService;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class KitchenTicketUpdateServiceImpl implements KitchenTicketUpdateService {

    private final KitchenTicketRepository ticketRepository;

    private final KitchenInboxRepository inboxRepository;

    private final KitchenEventPublisher eventPublisher;

    @Override
    @Transactional(readOnly = true)
    public PreparationFacts preparation(UUID tenantId, UUID branchId, UUID line) {
        var rows = ticketRepository.preparationFacts(
                tenantId, branchId, line, List.of(KitchenItemStatus.DONE, KitchenItemStatus.SERVED), KitchenItemStatus.DONE);
        var completions = new ArrayList<PreparationFacts.Completion>();
        for (var row : rows) {
            if (row[0] != null && row[6] != null) {
                completions.add(new PreparationFacts.Completion((UUID) row[0], (UUID) row[3],
                        (UUID) row[4], (Integer) row[5], (Instant) row[6]));
            }
        }
        var parts = new ArrayList<PreparationFacts.Part>();
        for (var row : rows) {
            var state = (KitchenItemStatus) row[1];
            if (row[0] == null || state == null
                    || ((Number) row[2]).longValue() > 0) {
                // Never treat a previous DONE followed by undo as an untouched ingredient.
                return new PreparationFacts(tenantId, branchId, line, List.of(), completions);
            }
            parts.add(new PreparationFacts.Part((UUID) row[0], state.name()));
        }
        return new PreparationFacts(tenantId, branchId, line, List.copyOf(parts), completions);
    }

    @Override
    @Transactional
    public void cancelItem(UUID tenantId, UUID branchId, CancelKitchenItemDto event) {
        String binding = event.expectedPartStates() == null ? "CANCEL_ITEM:" + event.orderItemId()
                : cancellationDigest(tenantId, branchId, event);
        if (!recordBoundEvent(event.eventId(), event.orderId(), event.orderItemId(), binding)) {
            return;
        }

        if (event.expectedPartStates() != null) {
            var locked = ticketRepository.lockCancellationParts(
                    tenantId, branchId, event.orderId(), event.orderItemId());
            var states = event.expectedPartStates();
            var facts = preparation(tenantId, branchId, event.orderItemId()).parts();
            if (states.isEmpty() || !states.keySet().equals(event.expectedPartIds())
                    || locked.size() != states.size() || facts.size() != states.size()
                    || facts.stream().anyMatch(part -> !Set.of("QUEUED", "IN_PROGRESS", "DONE").contains(part.state())
                            || !part.state().equals(states.get(part.partId())))) {
                throw new IllegalStateException("Kitchen preparation changed");
            }
        }

        Instant now = Instant.now();
        var tickets = findOrderTickets(tenantId, branchId, event.orderId());
        var expected = event.expectedPartIds();
        if (!expected.isEmpty()) {
            var arrived = tickets.stream()
                    .flatMap(ticket -> ticket.getItems().stream())
                    .filter(item -> event.orderItemId().equals(item.getOrderItemId()))
                    .map(KitchenTicketItem::getPartId)
                    .toList();
            if (!arrived.containsAll(expected)) {
                // Roll back the inbox receipt so the same event can be retried after the send.
                throw new IllegalStateException("Kitchen cancellation parts have not arrived");
            }
        }
        for (var ticket : tickets) {
            List<KitchenTicketItem> cancelledItems = new ArrayList<>();
            for (var item : ticket.getItems()) {
                if (event.orderItemId().equals(item.getOrderItemId())
                        && (expected.isEmpty() || expected.contains(item.getPartId()))) {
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
                        publishAfterCommit(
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
    }

    @Override
    @Transactional
    public void modifyItem(UUID tenantId, UUID branchId, ModifyKitchenItemDto event) {
        if (!recordEvent(event.eventId(), event.orderId(), event.orderItemId(), "MODIFY_ITEM")) {
            return;
        }

        Instant now = Instant.now();
        var tickets = findOrderTickets(tenantId, branchId, event.orderId());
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
                        publishAfterCommit(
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
    }

    @Override
    @Transactional
    public void moveTable(UUID tenantId, UUID branchId, MoveTableKitchenDto event) {
        boolean byLine = event.orderItemId() != null;
        if (byLine && (event.revision() == null || event.revision() < 1 || event.oldTableId() == null
                || event.newTableName() == null || event.newTableName().isBlank()
                || event.oldTableName() == null || event.oldTableName().isBlank())) {
            throw new IllegalArgumentException("Missing table routing information");
        }
        if (!recordEvent(event.eventId(), event.orderId(), event.newTableId(), "MOVE_TABLE")) {
            return;
        }

        if (byLine) {
            inboxRepository.acquireReceiptLock(event.orderId().getLeastSignificantBits());
        }
        var tickets = findOrderTickets(tenantId, branchId, event.orderId());
        if (byLine && tickets.stream().flatMap(t -> t.getItems().stream())
                .noneMatch(i -> event.orderItemId().equals(i.getOrderItemId()))) {
            // Roll the inbox back so an earlier send can arrive before the retry.
            throw new IllegalStateException("Kitchen line has not arrived");
        }
        for (var ticket : tickets) {
            if (ticket.getStatus() == KitchenTicketStatus.SERVED
                    || ticket.getStatus() == KitchenTicketStatus.CANCELLED) {
                continue;
            }
            String oldTableName = ticket.getTableName();
            String resolvedTableName =
                    (event.newTableName() != null && !event.newTableName().isBlank())
                            ? event.newTableName()
                            : "Bàn " + event.newTableId().toString().substring(0, 6).toUpperCase();
            var live = ticket.getItems().stream()
                    .filter(i -> i.getStatus() != KitchenItemStatus.SERVED
                            && i.getStatus() != KitchenItemStatus.CANCELLED)
                    .toList();
            if (byLine) {
                var moving = live.stream()
                        .filter(i -> event.orderItemId().equals(i.getOrderItemId()))
                        .filter(i -> i.getTableRevision() == null || i.getTableRevision() < event.revision())
                        .toList();
                if (moving.isEmpty()) {
                    continue;
                }
                for (var item : live) {
                    if (item.getServingTableId() == null) {
                        item.setServingTableId(ticket.getTableId());
                        item.setServingTableName(event.oldTableId().equals(ticket.getTableId())
                                ? event.oldTableName() : oldTableName);
                    }
                }
                for (var item : moving) {
                    item.setServingTableId(event.newTableId());
                    item.setServingTableName(resolvedTableName);
                    item.setTableRevision(event.revision());
                }
                boolean mixed = live.stream().map(KitchenTicketItem::getServingTableId).distinct().count() > 1;
                if (mixed) {
                    resolvedTableName = "Nhiều bàn";
                } else {
                    ticket.setTableId(event.newTableId());
                }
            } else {
                if (live.stream().anyMatch(i -> i.getTableRevision() != null)) {
                    continue;
                }
                ticket.setTableId(event.newTableId());
            }
            ticket.setTableName(resolvedTableName);
            ticket.setHasUnacknowledgedAlert(true);
            KitchenTicket savedTicket = ticketRepository.save(ticket);

            if (eventPublisher != null) {
                publishAfterCommit(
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
    }

    private boolean recordEvent(UUID eventId, UUID orderId, UUID targetId, String eventType) {
        return recordBoundEvent(eventId, orderId, targetId, eventType + ":" + targetId);
    }

    private String cancellationDigest(UUID tenant, UUID branch, CancelKitchenItemDto event) {
        if (!event.expectedPartStates().keySet().equals(event.expectedPartIds())) {
            throw new IllegalStateException("Kitchen cancellation parts mismatch");
        }
        String input = tenant + ":" + branch + ":" + event.orderId() + ":" + event.orderItemId()
                + ":" + new TreeMap<>(event.expectedPartStates()) + ":" + event.reason();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private boolean recordBoundEvent(UUID eventId, UUID orderId, UUID targetId, String binding) {
        long lockKey = eventId.getMostSignificantBits() ^ eventId.getLeastSignificantBits();
        inboxRepository.acquireReceiptLock(lockKey);
        var prior = inboxRepository.findByEventId(eventId);
        if (prior.isPresent()) {
            String previous = prior.get().getPayloadHash();
            // Legacy receipts use action:target. A digest must never replay as an unguarded request.
            if ((!binding.contains(":") || (previous != null && !previous.contains(":")))
                    && (!binding.equals(previous) || !orderId.equals(prior.get().getOrderId()))) {
                throw new IllegalStateException("Kitchen event identity mismatch");
            }
            return false;
        }

        KitchenInbox inbox = KitchenInbox.builder()
                .eventId(eventId)
                .orderId(orderId)
                .batchId(orderId)
                .ticketId(targetId)
                .payloadHash(binding)
                .build();
        inboxRepository.save(inbox);
        return true;
    }

    private List<KitchenTicket> findOrderTickets(UUID tenantId, UUID branchId, UUID orderId) {
        return ticketRepository.findByTenantIdAndBranchIdAndOrderId(tenantId, branchId, orderId);
    }

    private void publishAfterCommit(KitchenRealtimeEvent event) {
        KitchenEventPublisher.afterCommit(() -> eventPublisher.publishEvent(event));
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
}
