package com.bf.recipe.client.dto;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * DTO dữ liệu món ăn nhận từ catalog-service.
 */
public record ProductDto(
        UUID id,
        String productCode,
        String name,
        BigDecimal price,
        String unit,
        String status
) {
}

