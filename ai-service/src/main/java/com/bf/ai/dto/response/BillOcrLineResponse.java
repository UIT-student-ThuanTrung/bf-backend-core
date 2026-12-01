package com.bf.ai.dto.response;

import java.math.BigDecimal;

public record BillOcrLineResponse(
        String rawName,
        String purchaseUnit,
        String normalizedUnit,
        BigDecimal quantity,
        BigDecimal unitPrice,
        BigDecimal lineTotal,
        BigDecimal inferredUnitPrice,
        BigDecimal inferredLineTotal,
        BigDecimal confidence,
        String note
) {
}
