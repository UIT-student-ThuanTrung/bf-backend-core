package com.bf.inventory.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class StockQueryModels {
    private StockQueryModels() {}
    public record Balance(UUID ingredientId, UUID branchId, String ingredientCode, String name,
            String baseUnit, BigDecimal quantity, BigDecimal avgCost, BigDecimal minStock,
            BigDecimal stockValue, boolean belowMin, boolean isActive) {}
    public record Movement(String movementId, UUID branchId, UUID ingredientId,
            BigDecimal qtyChange, BigDecimal balanceAfter, String reason, String refType,
            UUID refId, BigDecimal costAtMoment, Instant createdAt, UUID createdBy,
            BigDecimal effectiveCostAtMoment,BigDecimal valuationAdjustment) {}
}
