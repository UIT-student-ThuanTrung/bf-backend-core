package com.bf.catalog.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record SalesQuoteResponse(
        UUID variantId,
        BigDecimal unitPriceSnapshot,
        BigDecimal vatRate,
        UUID prepAreaId,
        String revision,
        Instant verifiedAt,
        List<OptionQuote> options,
        UUID productId,
        UUID categoryId,
        String productName,
        String variantName
) {
    public SalesQuoteResponse(
            UUID variantId,
            BigDecimal unitPriceSnapshot,
            BigDecimal vatRate,
            UUID prepAreaId,
            String revision,
            Instant verifiedAt,
            List<OptionQuote> options) {
        this(variantId, unitPriceSnapshot, vatRate, prepAreaId, revision, verifiedAt,
                options, null, null, null, null);
    }
}
