package com.bf.catalog.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record QuoteFacts(int schemaVersion, UUID requestId, UUID tenantId, UUID branchId,
        UUID productId, UUID categoryId, UUID variantId, BigDecimal unitPriceSnapshot,
        BigDecimal vatRate, String revision, Instant verifiedAt, List<OptionQuote> options,
        String productName, String variantName) {}
