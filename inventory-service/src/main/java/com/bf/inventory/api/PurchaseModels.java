package com.bf.inventory.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class PurchaseModels {
    private PurchaseModels() {}

    public record SupplierInput(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 15) String phone,
            @Size(max = 14) String taxCode) {}

    public record Supplier(
            UUID supplierId, String name, String phone, String taxCode, boolean isActive) {}

    public record LineInput(
            @NotNull UUID ingredientId,
            @NotBlank @Size(max = 200) String rawName,
            @NotBlank @Size(max = 20) String purchaseUnit,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 9, fraction = 3)
                    BigDecimal quantity,
            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2) BigDecimal unitPrice,
            @Size(max = 255) String zeroPriceReason,
            @Size(max = 80) String lotCode, LocalDate expiryDate) {
        public LineInput(UUID ingredientId, String rawName, String purchaseUnit, BigDecimal quantity,
                         BigDecimal unitPrice, String zeroPriceReason) {
            this(ingredientId, rawName, purchaseUnit, quantity, unitPrice, zeroPriceReason, null, null);
        }
    }

    public record DraftInput(
            UUID supplierId,
            @NotNull @Pattern(regexp = "PAID|DEBT") String paymentMode,
            @Pattern(regexp = "CASH|BANK") String fund,
            @NotNull @Size(max = 200) List<@NotNull @Valid LineInput> lines,
            @Size(max = 500) String invoiceImageUrl) {
        public DraftInput(UUID supplierId, String paymentMode, String fund, List<LineInput> lines) {
            this(supplierId, paymentMode, fund, lines, null);
        }
    }

    public record Line(
            UUID lineId,
            UUID ingredientId,
            String rawName,
            String purchaseUnit,
            BigDecimal quantity,
            BigDecimal unitPrice,
            String zeroPriceReason,
            BigDecimal conversionFactor,
            BigDecimal baseQuantity,
            BigDecimal lineTotal,
            BigDecimal baselinePrice,
            BigDecimal baseUnitPrice,
            BigDecimal priceChangePercent, String lotCode, LocalDate expiryDate) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PurchaseReceipt")
    public record Receipt(
            UUID receiptId,
            UUID tenantId,
            UUID branchId,
            UUID supplierId,
            String source,
            String status,
            String paymentMode,
            String fund,
            BigDecimal totalAmount,
            long version,
            UUID confirmKey,
            UUID createdBy,
            Instant createdAt,
            UUID confirmedBy,
            Instant confirmedAt,
            List<Line> lines,
            String financialStatus,
            String invoiceImageUrl,
            UUID replacementReceiptId,
            UUID replacesReceiptId) {}

    public record ReceiptSummary(
            UUID receiptId,
            UUID tenantId,
            UUID branchId,
            UUID supplierId,
            String source,
            String status,
            String paymentMode,
            BigDecimal totalAmount,
            long version,
            Instant createdAt,
            String financialStatus) {}

    public record Confirm(
            @NotNull UUID confirmKey, boolean acknowledgeWarnings, UUID approvalId, UUID shiftId) {
        public Confirm(UUID confirmKey, boolean acknowledgeWarnings, UUID approvalId) {
            this(confirmKey, acknowledgeWarnings, approvalId, null);
        }
    }

    public enum Phase {
        PREPARING,
        OPEN,
        FROZEN,
        LOCKED
    }

    public record Transition(
            @NotNull UUID tenantId,
            @NotNull UUID branchId,
            @NotNull UUID shiftId,
            @NotBlank @Size(max = 80) String label,
            @NotNull Phase phase) {}

    public record ReceiptDrawer(@NotNull UUID shiftId, @NotNull String label) {}

    public record Settings(
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 6, fraction = 3)
                    BigDecimal warningPercent,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 6, fraction = 3)
                    BigDecimal approvalPercent) {}

    public record Warning(
            UUID ingredientId,
            BigDecimal baselinePrice,
            BigDecimal newPrice,
            BigDecimal changePercent,
            boolean approvalRequired) {}

    public record Quote(
            UUID receiptId,
            long version,
            String fingerprint,
            Settings settings,
            List<Warning> warnings) {}

    public record Expense(
            UUID eventId,
            UUID tenantId,
            UUID branchId,
            UUID receiptId,
            String fund,
            BigDecimal amount) {}
}
