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
        boolean isActive,
        String kind
) {
    public RawMaterialDto(UUID id, String code, String name, String unit, BigDecimal stock, BigDecimal min, boolean active) {
        this(id, code, name, unit, stock, min, active, "RAW");
    }
    public RawMaterialDto(UUID id, String materialCode, String materialName, String unit,
                          BigDecimal stockQuantity, BigDecimal minStockAlert) {
        this(id, materialCode, materialName, unit, stockQuantity, minStockAlert, true);
    }
}

