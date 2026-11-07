package com.bf.recipe.versioned;

import com.bf.common.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

@RestController @RequiredArgsConstructor @RequestMapping("/internal/recipes")
@PreAuthorize("hasRole('SERVICE_INVENTORY')")
public class ProductionRecipeController {
    private final VersionedRecipeService service;
    @GetMapping("/production/{recipeId}") public ApiResponse<RecipeApi.RecipeResponse> production(@PathVariable UUID recipeId) {
        return ApiResponse.success(service.production(recipeId));
    }
    @GetMapping("/consumption/{variantId}") public ApiResponse<RecipeApi.PreviewResponse> consumption(@PathVariable UUID variantId,
            @RequestParam BigDecimal quantity,@RequestParam(required=false) List<UUID> optionItemIds,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) Instant at) {
        return ApiResponse.success(service.preview(variantId,quantity,optionItemIds,at));
    }
}
