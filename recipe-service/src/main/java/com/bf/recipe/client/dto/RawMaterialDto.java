package com.bf.recipe.client.dto;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * DTO dữ liệu nguyên liệu thô nhận từ inventory-service.
 */
public record RawMaterialDto(
        UUID id,
        String materialCode,
        String materialName,
        String unit,
        BigDecimal stockQuantity,
        BigDecimal minStockAlert,
        boolean isActive
) {
    public RawMaterialDto(UUID id, String materialCode, String materialName, String unit,
                          BigDecimal stockQuantity, BigDecimal minStockAlert) {
        this(id, materialCode, materialName, unit, stockQuantity, minStockAlert, true);
    }
}

