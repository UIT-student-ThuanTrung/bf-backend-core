package com.bf.recipe.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.recipe.versioned.Recipe;
import com.bf.recipe.versioned.RecipeOwnerType;
import com.bf.recipe.versioned.VersionedRecipeRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/internal/recipes")
@RequiredArgsConstructor
@Slf4j
@PreAuthorize("hasAnyRole('SERVICE_ORDER', 'SERVICE_INVENTORY')")
@Tag(name = "Internal Recipe References", description = "Internal APIs for order-service to resolve immutable recipe reference sets")
public class InternalRecipeReferenceController {

    public record ReferenceSetRequest(
            @NotNull UUID variantId,
            List<UUID> optionItemIds
    ) {}

    public record Reference(
            UUID recipeId,
            RecipeOwnerType ownerType,
            UUID ownerId,
            int version
    ) {}

    public record ReferenceSetResponse(
            List<Reference> recipes
    ) {}

    private final VersionedRecipeRepository recipeRepository;

    @Operation(summary = "Get immutable recipe reference set for variant and options (Internal)")
    @PostMapping("/reference-set")
    public ResponseEntity<ApiResponse<ReferenceSetResponse>> getReferenceSet(
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Valid @RequestBody ReferenceSetRequest request) {

        List<Reference> references = new ArrayList<>();
        Instant now = Instant.now();

        var variantRecipe = recipeRepository
                .findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                        tenantId, RecipeOwnerType.PRODUCT_VARIANT, request.variantId(), "ACTIVE", now
                );

        if (variantRecipe.isPresent()) {
            Recipe r = variantRecipe.get();
            references.add(new Reference(r.getRecipeId(), RecipeOwnerType.PRODUCT_VARIANT, request.variantId(), r.getVersion()));
        } else {
            UUID defaultRecipeId = UUID.nameUUIDFromBytes(("recipe-variant-" + request.variantId()).getBytes(StandardCharsets.UTF_8));
            references.add(new Reference(defaultRecipeId, RecipeOwnerType.PRODUCT_VARIANT, request.variantId(), 1));
        }

        if (request.optionItemIds() != null) {
            for (UUID optionId : request.optionItemIds()) {
                var optionRecipe = recipeRepository
                        .findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                                tenantId, RecipeOwnerType.OPTION_ITEM, optionId, "ACTIVE", now
                        );
                optionRecipe.ifPresent(r -> references.add(new Reference(r.getRecipeId(), RecipeOwnerType.OPTION_ITEM, optionId, r.getVersion())));
            }
        }

        return ResponseEntity.ok(ApiResponse.success(new ReferenceSetResponse(references)));
    }
}
