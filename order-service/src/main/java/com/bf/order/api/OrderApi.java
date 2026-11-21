package com.bf.order.api;

import com.bf.order.domain.ManualDiscountCalculator;
import com.bf.order.domain.Order;
import com.bf.order.domain.ServiceFeeCalculator;
import com.bf.order.domain.VatCalculator;
import com.bf.order.persistence.OrderRepository.Stored;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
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

    public record ApplyDiscountInput(
            ManualDiscountCalculator.AdjustmentInput orderDiscount,
            List<ManualDiscountCalculator.LineAdjustment> lineDiscounts) {}

    public record ApplyServiceFeeInput(
            @NotNull ServiceFeeCalculator.Mode mode,
            String policyVersion,
            BigDecimal rate,
            String basisLabel) {}

    public record PaymentInput(
            @NotNull @Pattern(regexp = "CASH|VIETQR|CARD|OTHER") String paymentMethod,
            @NotNull @DecimalMin("1") BigDecimal amount,
            String transactionReference) {}

    public record CancelItemInput(@NotBlank String reason) {}

    public record MoveTableInput(@NotNull UUID targetTableId) {}

    public record MergeOrderInput(@NotNull UUID targetOrderId) {}

    public record SplitOrderInput(
            @NotNull UUID newOrderId,
            @NotEmpty List<@NotNull UUID> orderItemIds,
            @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"},format="uuid") UUID newTableId) {}

    public record View(UUID orderId, UUID tenantId, UUID branchId, UUID shiftId,
                       @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"},format="uuid") UUID tableId,
                       Order.Source source, Order.Status status, boolean holdsTable, int version,
                       UUID createdBy, Instant createdAt, List<Order.Item> items,
                       List<Order.Batch> batches, VatCalculator.Snapshot totals,
                       Order.Type orderType,
                       @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"},maxLength=10) String queueNo,
                       @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"},format="date") java.time.LocalDate businessDate,
                       Order.OrderDiscount orderDiscount,
                       List<Order.LineDiscount> lineDiscounts,
                       Order.ServiceFee serviceFee,
                       List<Order.Payment> payments,
                       BigDecimal finalPayable,
                       BigDecimal paidTotal,
                       BigDecimal balanceDue) {
        public View {
            if (orderType == null && tableId != null) orderType = Order.Type.DINE_IN;
            if (lineDiscounts == null) lineDiscounts = List.of();
            if (payments == null) payments = List.of();
        }
        public View(UUID orderId, UUID tenantId, UUID branchId, UUID shiftId, UUID tableId,
                    Order.Source source, Order.Status status, boolean holdsTable, int version,
                    UUID createdBy, Instant createdAt, List<Order.Item> items,
                    List<Order.Batch> batches, VatCalculator.Snapshot totals,
                    Order.Type orderType, String queueNo, java.time.LocalDate businessDate) {
            this(orderId, tenantId, branchId, shiftId, tableId, source, status, holdsTable, version,
                    createdBy, createdAt, items, batches, totals, orderType, queueNo, businessDate,
                    null, List.of(), null, List.of(),
                    totals != null ? totals.gross() : BigDecimal.ZERO, BigDecimal.ZERO,
                    totals != null ? totals.gross() : BigDecimal.ZERO);
        }
        public View(UUID orderId, UUID tenantId, UUID branchId, UUID shiftId, UUID tableId,
                    Order.Source source, Order.Status status, boolean holdsTable, int version,
                    UUID createdBy, Instant createdAt, List<Order.Item> items, List<Order.Batch> batches, VatCalculator.Snapshot totals) {
            this(orderId, tenantId, branchId, shiftId, tableId, source, status, holdsTable, version,
                    createdBy, createdAt, items, batches, totals, Order.Type.DINE_IN, null, null);
        }
        public static View of(Stored stored) {
            var order = stored.order();
            return new View(order.orderId(), order.tenantId(), order.branchId(), order.shiftId(), order.tableId(),
                    order.source(), order.status(), order.holdsTable(), stored.version(), order.createdBy(), order.createdAt(),
                    order.items(), order.batches(), order.totals(), order.orderType(), order.queueNo(),
                    order.queueContext() == null ? null : order.queueContext().businessDate(),
                    order.orderDiscount(), order.lineDiscounts(), order.serviceFee(), order.payments(),
                    order.finalPayable(), order.paidTotal(), order.balanceDue());
        }
    }
    public record Result(View order, UUID operationId) {}
    public record Delivery(UUID eventId, String target, boolean acknowledged, int attempts, String errorCode, boolean quarantined) {}
    public record Operation(UUID operationId, UUID orderId, String status, List<Delivery> deliveries) {}
}
