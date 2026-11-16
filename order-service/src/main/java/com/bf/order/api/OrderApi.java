package com.bf.order.api;

import com.bf.order.domain.Order;
import com.bf.order.domain.VatCalculator;
import com.bf.order.persistence.OrderRepository.Stored;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;

public final class OrderApi {
    private OrderApi() {}
    @io.swagger.v3.oas.annotations.media.Schema(description="DINE_IN (also the legacy default) requires tableId. TAKEAWAY must specify orderType, source POS and null/absent tableId.")
    public record Create(@NotNull UUID orderId, @NotNull UUID shiftId,
                         @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"},format="uuid") UUID tableId,
                         @NotNull Order.Source source,
                         @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                         Order.Type orderType) {
        public Create(UUID orderId, UUID shiftId, UUID tableId, Order.Source source) { this(orderId,shiftId,tableId,source,null); }
        public Order.Type effectiveType() { return orderType == null ? Order.Type.DINE_IN : orderType; }
    }
    public record ItemInput(@NotNull UUID variantId, @Min(1) int quantity,
                            @NotNull @Size(max = 100) List<@NotNull UUID> optionItemIds,
                            @Size(max = 200) String note) {}
    public record Send(@NotEmpty @Size(max = 100) List<@NotNull UUID> orderItemIds) {}
    public record View(UUID orderId, UUID tenantId, UUID branchId, UUID shiftId,
                       @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"},format="uuid") UUID tableId,
                       Order.Source source, Order.Status status, boolean holdsTable, int version,
                       UUID createdBy, Instant createdAt, List<Order.Item> items,
                       List<Order.Batch> batches, VatCalculator.Snapshot totals,
                       Order.Type orderType,
                       @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"},maxLength=10) String queueNo,
                       @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"},format="date") java.time.LocalDate businessDate) {
        public View {
            if (orderType == null && tableId != null) orderType = Order.Type.DINE_IN;
        }
        public View(UUID orderId, UUID tenantId, UUID branchId, UUID shiftId, UUID tableId,
                    Order.Source source, Order.Status status, boolean holdsTable, int version,
                    UUID createdBy, Instant createdAt, List<Order.Item> items, List<Order.Batch> batches, VatCalculator.Snapshot totals) {
            this(orderId,tenantId,branchId,shiftId,tableId,source,status,holdsTable,version,createdBy,createdAt,items,batches,totals,Order.Type.DINE_IN,null,null);
        }
        public static View of(Stored stored) {
            var order = stored.order();
            return new View(order.orderId(), order.tenantId(), order.branchId(), order.shiftId(), order.tableId(),
                    order.source(), order.status(), order.holdsTable(), stored.version(), order.createdBy(), order.createdAt(),
                    order.items(), order.batches(), order.totals(), order.orderType(), order.queueNo(),
                    order.queueContext() == null ? null : order.queueContext().businessDate());
        }
    }
    public record Result(View order, UUID operationId) {}
    public record Delivery(UUID eventId, String target, boolean acknowledged, int attempts, String errorCode, boolean quarantined) {}
    public record Operation(UUID operationId, UUID orderId, String status, List<Delivery> deliveries) {}
}
