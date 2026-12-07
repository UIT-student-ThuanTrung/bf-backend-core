package com.bf.catalog.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

public record QuoteV2Request(@Min(2) int schemaVersion, @NotNull UUID requestId,
        @NotNull UUID tenantId, @NotNull UUID branchId, @NotNull UUID variantId,
        @Min(1) int quantity, @NotNull List<@NotNull UUID> optionItemIds, String note) {}
