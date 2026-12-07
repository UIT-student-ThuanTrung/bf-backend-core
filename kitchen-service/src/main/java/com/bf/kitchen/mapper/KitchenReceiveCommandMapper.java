package com.bf.kitchen.mapper;

import com.bf.kitchen.dto.request.ItemDto;
import com.bf.kitchen.dto.request.KitchenEventDto;
import com.bf.kitchen.dto.request.PartDto;
import com.bf.kitchen.dto.request.TakeawayKitchenEventDto;
import com.bf.kitchen.service.KitchenTicketReceiveService.Admission;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceiveCommand;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceiveItem;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceivePart;

import java.util.List;
import java.util.UUID;

public final class KitchenReceiveCommandMapper {

    private KitchenReceiveCommandMapper() {}

    public static ReceiveCommand toDineInCommand(
            KitchenEventDto event, UUID tenantId, UUID branchId, Admission admission
    ) {
        return new ReceiveCommand(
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
                admission);
    }

    public static ReceiveCommand toTakeawayCommand(
            TakeawayKitchenEventDto event, UUID tenantId, UUID branchId, Admission admission
    ) {
        return new ReceiveCommand(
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
                admission);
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
}
