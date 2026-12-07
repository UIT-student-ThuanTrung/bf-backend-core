package com.bf.catalog.dto.response;

import java.math.BigDecimal;
import java.util.UUID;

public record OptionQuote(
        UUID optionItemId,
        BigDecimal priceDeltaSnapshot,
        String optionName,
        String optionGroupName
) {
    public OptionQuote(UUID optionItemId, BigDecimal priceDeltaSnapshot) {
        this(optionItemId, priceDeltaSnapshot, null, null);
    }
}
