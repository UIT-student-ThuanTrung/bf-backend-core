package com.bf.order.api;

import com.bf.order.domain.ManualDiscountCalculator;
import com.bf.order.domain.Order;
import com.bf.order.domain.SentItemChange.Actual;
import com.bf.order.domain.SentItemChange.Fact;
import com.bf.order.domain.ServiceFeeCalculator;
import com.bf.order.domain.VatCalculator;
import com.bf.order.persistence.OrderRepository.Stored;
import com.fasterxml.jackson.annotation.JsonInclude;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class OrderApi {
    private OrderApi() {}

    @Schema(
            description =
                    "DINE_IN (also the legacy default) requires tableId. TAKEAWAY must specify"
                            + " orderType, source POS and null/absent tableId.")
    public record Create(
            @NotNull UUID orderId,
            @NotNull UUID shiftId,
            @Schema(
                            types = {"string", "null"},
                            format = "uuid")
                    UUID tableId,
            @NotNull Order.Source source,
            @JsonInclude(JsonInclude.Include.NON_NULL) Order.Type orderType,
            @JsonInclude(JsonInclude.Include.NON_NULL) UUID reservationId) {
        public Create(UUID orderId, UUID shiftId, UUID tableId, Order.Source source, Order.Type orderType) {
            this(orderId, shiftId, tableId, source, orderType, null);
        }

        public Create(UUID orderId, UUID shiftId, UUID tableId, Order.Source source) {
            this(orderId, shiftId, tableId, source, null);
        }

        public Order.Type effectiveType() {
            return orderType == null ? Order.Type.DINE_IN : orderType;
        }
    }

    public record ItemInput(
            @NotNull UUID variantId,
            @Min(1) int quantity,
            @NotNull @Size(max = 100) List<@NotNull UUID> optionItemIds,
            @Size(max = 200) String note) {}

    public record Send(@NotEmpty @Size(max = 100) List<@NotNull UUID> orderItemIds) {}

    public record ApplyDiscountInput(
            ManualDiscountCalculator.AdjustmentInput orderDiscount,
            List<ManualDiscountCalculator.LineAdjustment> lineDiscounts) {}

    public record DemoDiscountAvailability(boolean available) {}

    public record ApprovedDiscountInput(
            @NotNull @Valid ApplyDiscountInput discount,
            @NotNull UUID approverId,
            @NotNull @Pattern(regexp = "[0-9]{4}") String pin) {
        @Override
        public String toString() {
            return "Discount approval request";
        }
    }

    public record ApplyServiceFeeInput(
            @NotNull ServiceFeeCalculator.Mode mode,
            String policyVersion,
            BigDecimal rate,
            String basisLabel) {}

    public record TakeawayTicket(@NotNull UUID orderId, @NotBlank String queueNo) {}

    public record PaymentInput(
            @NotNull @Pattern(regexp = "CASH|CARD|OTHER") String paymentMethod,
            @NotNull @DecimalMin("1") BigDecimal amount,
            @Schema(description = "Required nonblank external transaction ID for CARD and OTHER (up to 128 characters).")
                    String transactionReference,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 255) String substituteReason,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Min(1) Integer billNumber) {
        public PaymentInput(String paymentMethod, BigDecimal amount, String reference, String reason) {
            this(paymentMethod, amount, reference, reason, null);
        }

        public PaymentInput(String paymentMethod, BigDecimal amount, String transactionReference) {
            this(paymentMethod, amount, transactionReference, null);
        }
    }

    public record SentCancellation(
            @NotBlank String reason, @Min(1) Integer quantity, @Size(max = 200) String note,
            UUID approverId, @Pattern(regexp = "[0-9]{4}") String pin,
            @Size(max = 100) List<@NotNull Actual> actuals,
            @Size(max = 1000) List<@NotNull Fact> expected) {
        @Override
        public String toString() {
            return "SentCancellation[redacted]";
        }
    }

    public record CancelItemInput(@NotBlank String reason) {}

    public record MoveTableInput(@NotNull UUID targetTableId) {}

    public record MergeOrderInput(
            @NotNull UUID targetOrderId,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(min = 1) List<@NotNull UUID> orderItemIds) {
        public MergeOrderInput(UUID targetOrderId) {
            this(targetOrderId, null);
        }
    }

    public record EqualBillRequest(@NotNull @Min(2) Integer people, @NotNull @DecimalMin("2") BigDecimal total) {}

    public record SplitOrderInput(
            @NotNull UUID newOrderId,
            @NotEmpty List<@NotNull UUID> orderItemIds,
            @NotNull UUID newTableId) {}

    public record View(
            UUID orderId,
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            @Schema(
                            types = {"string", "null"},
                            format = "uuid")
                    UUID tableId,
            Order.Source source,
            Order.Status status,
            boolean holdsTable,
            int version,
            UUID createdBy,
            Instant createdAt,
            List<Order.Item> items,
            List<Order.Batch> batches,
            VatCalculator.Snapshot totals,
            Order.Type orderType,
            @Schema(
                            types = {"string", "null"},
                            maxLength = 10)
                    String queueNo,
            @Schema(
                            types = {"string", "null"},
                            format = "date")
                    LocalDate businessDate,
            Order.OrderDiscount orderDiscount,
            List<Order.LineDiscount> lineDiscounts,
            Order.ServiceFee serviceFee,
            List<Order.Payment> payments,
            BigDecimal finalPayable,
            BigDecimal paidTotal,
            BigDecimal balanceDue,
            List<UUID> refundedItemIds,
            boolean refundApprovalRequired) {
        public View {
            if (orderType == null && tableId != null) {
                orderType = Order.Type.DINE_IN;
            }
            if (lineDiscounts == null) {
                lineDiscounts = List.of();
            }
            if (payments == null) {
                payments = List.of();
            }
        }

        public View(
                UUID orderId,
                UUID tenantId,
                UUID branchId,
                UUID shiftId,
                UUID tableId,
                Order.Source source,
                Order.Status status,
                boolean holdsTable,
                int version,
                UUID createdBy,
                Instant createdAt,
                List<Order.Item> items,
                List<Order.Batch> batches,
                VatCalculator.Snapshot totals,
                Order.Type orderType,
                String queueNo,
                LocalDate businessDate) {
            this(
                    orderId,
                    tenantId,
                    branchId,
                    shiftId,
                    tableId,
                    source,
                    status,
                    holdsTable,
                    version,
                    createdBy,
                    createdAt,
                    items,
                    batches,
                    totals,
                    orderType,
                    queueNo,
                    businessDate,
                    null,
                    List.of(),
                    null,
                    List.of(),
                    totals != null ? totals.gross() : BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    totals != null ? totals.gross() : BigDecimal.ZERO,
                    List.of(),
                    false);
        }

        public View(
                UUID orderId,
                UUID tenantId,
                UUID branchId,
                UUID shiftId,
                UUID tableId,
                Order.Source source,
                Order.Status status,
                boolean holdsTable,
                int version,
                UUID createdBy,
                Instant createdAt,
                List<Order.Item> items,
                List<Order.Batch> batches,
                VatCalculator.Snapshot totals) {
            this(
                    orderId,
                    tenantId,
                    branchId,
                    shiftId,
                    tableId,
                    source,
                    status,
                    holdsTable,
                    version,
                    createdBy,
                    createdAt,
                    items,
                    batches,
                    totals,
                    Order.Type.DINE_IN,
                    null,
                    null);
        }

        public static View of(Stored stored) {
            return of(stored, false);
        }

        public static View of(Stored stored, boolean refundApprovalRequired) {
            var order = stored.order();
            return new View(
                    order.orderId(),
                    order.tenantId(),
                    order.branchId(),
                    order.shiftId(),
                    order.tableId(),
                    order.source(),
                    order.status(),
                    order.holdsTable(),
                    stored.version(),
                    order.createdBy(),
                    order.createdAt(),
                    order.items(),
                    order.batches(),
                    order.totals(),
                    order.orderType(),
                    order.queueNo(),
                    order.queueContext() == null ? null : order.queueContext().businessDate(),
                    order.orderDiscount(),
                    order.lineDiscounts(),
                    order.serviceFee(),
                    order.payments(),
                    order.finalPayable(),
                    order.paidTotal(),
                    order.balanceDue(),
                    stored.refundedItemIds(),
                    refundApprovalRequired);
        }
    }

    public record Result(View order, UUID operationId) {}

    public record Delivery(
            UUID eventId,
            String target,
            boolean acknowledged,
            int attempts,
            String errorCode,
            boolean quarantined) {}

    public record Operation(
            UUID operationId, UUID orderId, String status, List<Delivery> deliveries) {}
}
