package com.bf.inventory.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class StockQueryModels {
    private StockQueryModels() {}

    public record Balance(
            UUID ingredientId,
            UUID tenantId,
            UUID branchId,
            String ingredientCode,
            String name,
            String baseUnit,
            BigDecimal quantity,
            BigDecimal avgCost,
            BigDecimal minStock,
            @Schema(
                            types = {"number", "null"},
                            description =
                                    "Null when valuation reconciliation is pending; never interpret"
                                        + " as zero")
                    BigDecimal stockValue,
            boolean belowMin,
            boolean isActive) {}

    public record Movement(
            String movementId,
            UUID tenantId,
            UUID branchId,
            UUID ingredientId,
            BigDecimal qtyChange,
            BigDecimal balanceAfter,
            String reason,
            String refType,
            UUID refId,
            @Schema(
                            types = {"number", "null"},
                            description = "Immutable original cost; null when not known at posting")
                    BigDecimal costAtMoment,
            Instant createdAt,
            UUID createdBy,
            @Schema(
                            types = {"number", "null"},
                            description =
                                    "Original cost or reconciled projection; null while pending")
                    BigDecimal effectiveCostAtMoment,
            BigDecimal valuationAdjustment,
            @Schema(
                            description =
                                    "Parent document in this branch, when available. Reversal of a"
                                        + " receipt links to the original receipt.")
                    UUID sourceDocumentId) {}
}
