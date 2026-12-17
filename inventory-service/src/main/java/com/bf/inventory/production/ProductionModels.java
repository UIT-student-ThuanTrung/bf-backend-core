package com.bf.inventory.production;

import com.fasterxml.jackson.annotation.JsonCreator;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ProductionModels {

    private ProductionModels() {
    }

    public record UsedIngredient(@NotNull UUID ingredientId,
            @NotNull @Positive @Digits(integer = 9, fraction = 3) BigDecimal quantity) {}

    public record RefundWaste(@NotNull UUID sourcePartId, @NotNull UUID orderId,
            @NotNull UUID orderItemId, @NotNull UUID refundOperationId) {}

    public record CancellationWaste(@NotNull UUID sourcePartId, @NotNull UUID orderId,
            @NotNull UUID orderItemId, @NotNull UUID reviewer, @NotBlank @Size(max = 100) String reason,
            boolean referenceOnly, @NotNull List<@Valid @NotNull UsedIngredient> used) {}

    public record Component(UUID ingredientId, BigDecimal quantity, String baseUnit) {
    }

    public record RecipeSnapshot(
            UUID recipeId,
            UUID ingredientId,
            int version,
            BigDecimal outputQuantity,
            String outputUnit,
            List<Component> components,
            Instant effectiveFrom) {
        public RecipeSnapshot(
                UUID recipeId,
                UUID ingredientId,
                int version,
                BigDecimal outputQuantity,
                String outputUnit,
                List<Component> components) {
            this(recipeId, ingredientId, version, outputQuantity, outputUnit, components, Instant.EPOCH);
        }
    }

    public record DraftInput(
            @NotNull UUID batchId,
            @NotNull UUID recipeId,
            @NotNull @Positive @Digits(integer = 9, fraction = 3) BigDecimal plannedOutput) {
    }

    public record ActualInput(
            @NotNull UUID ingredientId,
            @NotNull @DecimalMin("0") @Digits(integer = 9, fraction = 3) BigDecimal quantity,
            @NotBlank String baseUnit) {
    }

    public record ConfirmInput(
            @NotNull UUID confirmKey,
            @NotNull @DecimalMin("0") @Digits(integer = 9, fraction = 3) BigDecimal actualOutput,
            @NotNull Instant producedAt,
            @NotNull Instant expiresAt,
            @NotEmpty List<@NotNull @Valid ActualInput> inputs,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 2) BigDecimal abnormalLoss,
            @NotBlank @Size(max = 500) String reason) {
    }

    public record Consumption(
            @NotNull UUID sourcePartId,
            @NotNull UUID variantId,
            @NotNull @Positive @Digits(integer = 9, fraction = 3) BigDecimal quantity,
            @NotNull Instant occurredAt,
            @NotNull List<@NotNull UUID> optionItemIds,
            @NotNull Trigger trigger,
            UUID sourceEpoch,
            @Positive Long sourceSequence,
            UUID sourceEventId) {
        public Consumption(UUID sourcePartId, UUID variantId, BigDecimal quantity, Instant occurredAt,
                List<UUID> optionItemIds, Trigger trigger) {
            this(sourcePartId, variantId, quantity, occurredAt, optionItemIds, trigger, null, null, null);
        }

        public boolean hasSourceMetadata() {
            return sourceEpoch != null || sourceSequence != null || sourceEventId != null;
        }

        public boolean sequenced() {
            return sourceEpoch != null && sourceSequence != null && sourceSequence > 0 && sourceEventId != null;
        }
    }

    public enum Trigger {
        DONE,
        SENT_WITHOUT_KDS;

        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Trigger fromWire(String name) {
            return Trigger.valueOf(name);
        }
    }

    public record Waste(
            @NotNull UUID operationKey,
            @NotNull @Positive @Digits(integer = 9, fraction = 3) BigDecimal quantity,
            @NotBlank @Size(max = 500) String reason) {
    }

    public record Reversal(
            @NotNull UUID operationKey,
            @NotBlank @Size(max = 500) String reason) {
    }

    public record Batch(
            UUID batchId,
            UUID tenantId,
            UUID branchId,
            UUID ingredientId,
            String status,
            long version,
            BigDecimal plannedOutput,
            RecipeSnapshot recipe) {
    }

    public record Line(
            UUID lineId,
            UUID ingredientId,
            BigDecimal quantity,
            BigDecimal unitCost,
            String costStatus,
            BigDecimal unallocatedQuantity) {
    }

    public record Document(
            UUID documentId,
            UUID tenantId,
            UUID branchId,
            String operation,
            Instant occurredAt,
            String payload,
            BigDecimal abnormalLoss,
            List<Line> lines,
            List<String> warnings) {
        public Document(
                UUID id,
                UUID tenantId,
                UUID branchId,
                String op,
                Instant at,
                String payload,
                BigDecimal loss,
                List<Line> lines) {
            this(id, tenantId, branchId, op, at, payload, loss, lines, List.of());
        }
    }

    public record Lot(
            UUID lotId,
            UUID tenantId,
            UUID branchId,
            UUID batchId,
            UUID ingredientId,
            Instant producedAt,
            Instant expiresAt,
            BigDecimal receivedQuantity,
            BigDecimal remainingQuantity,
            boolean blocked,
            boolean usable,
            String costStatus) {
    }

    public record Deficit(
            UUID lineId,
            UUID ingredientId,
            Instant occurredAt,
            BigDecimal originalQuantity,
            BigDecimal outstandingQuantity) {
    }

    public record ConsumptionSnapshot(String payload, List<Component> components) {
    }
}
