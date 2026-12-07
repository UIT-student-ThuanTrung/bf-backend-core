package com.bf.catalog.dto.response;

import com.bf.catalog.service.RecipeOwnerQueryService;

import java.util.List;
import java.util.UUID;

public record RecipeOwnerContext(int schemaVersion, UUID requestId, UUID tenantId, UUID branchId,
        List<UUID> selectedOptionItemIds, RecipeOwnerQueryService.Owner owner) {}
