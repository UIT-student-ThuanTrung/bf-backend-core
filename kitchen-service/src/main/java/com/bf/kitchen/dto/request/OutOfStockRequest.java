package com.bf.kitchen.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutOfStockRequest {
    @NotNull(message = "Product ID is required")
    private UUID productId;
    private String productName;
    private String reason;
}
