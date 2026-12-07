package com.bf.catalog.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

public record SalesQuoteRequest(
        @NotNull UUID variantId,
        @Min(1) int quantity,
        @NotNull List<UUID> optionItemIds,
        String note
) {}
