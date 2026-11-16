package com.bf.order.api;

import com.bf.order.domain.Order;
import com.bf.order.domain.VatCalculator;
import com.bf.order.persistence.OrderRepository.Stored;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;

public final class OrderApi {
    private OrderApi() {}
    public record Create(@NotNull UUID orderId, @NotNull UUID shiftId, @NotNull UUID tableId,
                         @NotNull Order.Source source) {}
    public record ItemInput(@NotNull UUID variantId, @Min(1) int quantity,
                            @NotNull @Size(max = 100) List<@NotNull UUID> optionItemIds,
                            @Size(max = 200) String note) {}
    public record Send(@NotEmpty @Size(max = 100) List<@NotNull UUID> orderItemIds) {}
    public record View(UUID orderId, UUID tenantId, UUID branchId, UUID shiftId, UUID tableId,
                       Order.Source source, Order.Status status, boolean holdsTable, int version,
                       UUID createdBy, Instant createdAt, List<Order.Item> items,
                       List<Order.Batch> batches, VatCalculator.Snapshot totals) {
        public static View of(Stored stored) {
            var order = stored.order();
            return new View(order.orderId(), order.tenantId(), order.branchId(), order.shiftId(), order.tableId(),
                    order.source(), order.status(), order.holdsTable(), stored.version(), order.createdBy(), order.createdAt(),
                    order.items(), order.batches(), order.totals());
        }
    }
    public record Result(View order, UUID operationId) {}
    public record Delivery(UUID eventId, String target, boolean acknowledged, int attempts, String errorCode, boolean quarantined) {}
    public record Operation(UUID operationId, UUID orderId, String status, List<Delivery> deliveries) {}
}
