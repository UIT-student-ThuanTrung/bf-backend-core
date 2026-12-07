package com.bf.catalog.controller;

import com.bf.catalog.dto.response.OptionDefinition;
import com.bf.catalog.dto.response.OptionGroupDefinition;
import com.bf.catalog.dto.response.RecipeOwnerResponse;
import com.bf.catalog.entity.enums.RecipeOwnerType;
import com.bf.catalog.service.RecipeOwnerQueryService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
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

    @GetMapping("/{ownerType}/{ownerId}")
    @Operation(summary = "Xác thực Size hoặc Topping sở hữu công thức (UC-07)")
    public ResponseEntity<ApiResponse<RecipeOwnerResponse>> get(
            @PathVariable RecipeOwnerType ownerType, @PathVariable UUID ownerId
    ) {
        var owner = query.get(RecipeOwnerQueryService.OwnerType.valueOf(ownerType.name()), ownerId);
        var definitions = owner.optionGroups().stream()
                .map(group -> new OptionGroupDefinition(group.optionGroupId(), group.selectionType(),
                        group.minSelect(), group.maxSelect(), group.required(),
                        group.options().stream()
                                .map(option -> new OptionDefinition(option.optionItemId(), option.topping()))
                                .toList()))
                .toList();
        RecipeOwnerResponse response = new RecipeOwnerResponse(ownerType, owner.ownerId(), owner.productId(),
                owner.active(), owner.allowedOptionItemIds(), definitions);
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
