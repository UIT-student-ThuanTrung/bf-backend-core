package com.bf.kitchen.internal.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record RouteItemDto(
        UUID orderItemId,

        @NotNull(message = "Product ID must not be null")
        UUID productId,

        UUID categoryId,

        String productName,

        Integer quantity,

        String note,

        String options
) {
}
