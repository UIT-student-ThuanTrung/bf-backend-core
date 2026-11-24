package com.bf.catalog.controller;

import com.bf.catalog.service.RecipeOwnerQueryService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tenant-scoped identities used by Recipe; never accepts a product ID as a size ID. */
@RestController
@RequestMapping("/api/v1/products/recipe-owners")
@RequiredArgsConstructor
public class RecipeOwnerController {
    private final RecipeOwnerQueryService query;

    public enum OwnerType { PRODUCT_VARIANT, OPTION_ITEM }
    public record OptionDefinition(UUID optionItemId, boolean topping) {}
    public record OptionGroupDefinition(UUID optionGroupId, String selectionType, int minSelect,
            int maxSelect, boolean required, List<OptionDefinition> options) {}
    public record RecipeOwnerResponse(OwnerType ownerType, UUID ownerId, UUID productId,
            boolean active, List<UUID> allowedOptionItemIds, List<OptionGroupDefinition> optionGroups) {}

    @GetMapping("/{ownerType}/{ownerId}")
    @Operation(summary = "Xác thực Size hoặc Topping sở hữu công thức (UC-07)")
    public ApiResponse<RecipeOwnerResponse> get(@PathVariable OwnerType ownerType, @PathVariable UUID ownerId) {
        var owner = query.get(RecipeOwnerQueryService.OwnerType.valueOf(ownerType.name()), ownerId);
        var definitions = owner.optionGroups().stream()
                .map(group -> new OptionGroupDefinition(group.optionGroupId(), group.selectionType(),
                        group.minSelect(), group.maxSelect(), group.required(),
                        group.options().stream()
                                .map(option -> new OptionDefinition(option.optionItemId(), option.topping()))
                                .toList()))
                .toList();
        return ApiResponse.success(new RecipeOwnerResponse(ownerType, owner.ownerId(), owner.productId(),
                owner.active(), owner.allowedOptionItemIds(), definitions));
    }
}
