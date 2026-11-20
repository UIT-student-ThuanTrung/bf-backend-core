package com.bf.kitchen.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutOfStockResponse {
    private UUID productId;
    private String productName;
    private String reason;
    private UUID reportedBy;
    private Instant createdAt;
}
