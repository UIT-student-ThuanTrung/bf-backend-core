package com.bf.catalog.dto.response;

import com.bf.catalog.entity.enums.RecipeOwnerType;

import java.util.List;
import java.util.UUID;

public record RecipeOwnerResponse(RecipeOwnerType ownerType, UUID ownerId, UUID productId,
        boolean active, List<UUID> allowedOptionItemIds, List<OptionGroupDefinition> optionGroups) {}
