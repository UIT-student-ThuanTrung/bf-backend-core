package com.bf.catalog.dto.request;

import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public record RecipeOwnerContextRequest(int schemaVersion, @NotNull UUID requestId, @NotNull UUID tenantId,
        @NotNull UUID branchId, @NotNull UUID variantId,
        @NotNull List<@NotNull UUID> optionItemIds) {}
