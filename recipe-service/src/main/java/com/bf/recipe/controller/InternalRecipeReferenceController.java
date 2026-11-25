package com.bf.recipe.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.recipe.reference.RecipeReferenceService;
import com.bf.recipe.reference.RecipeReferenceService.ReferenceFailure;
import com.bf.recipe.security.RecipeReferenceSecurity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.validation.Valid;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;

@RestController
@RequiredArgsConstructor
@SecurityScheme(name = "legacyRecipeReferenceService", type = SecuritySchemeType.APIKEY, in = SecuritySchemeIn.HEADER,
        paramName = "X-Internal-Secret", description = "Retired profile only: configured legacy service secret and tenant header; returns410. Never accepted by v2.")
public class InternalRecipeReferenceController {
    private final RecipeReferenceService service;

    @PostMapping("/internal/recipes/reference-set")
    @ResponseStatus(HttpStatus.GONE)
    @PreAuthorize("hasAnyRole('SERVICE_ORDER', 'SERVICE_INVENTORY')")
    @Operation(operationId = "getReferenceSet", deprecated = true, summary = "Retired reference profile; migrate new sends to scoped v2",
            security = @SecurityRequirement(name = "legacyRecipeReferenceService"))
    @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true, description = "Legacy syntactic tenant context; this retired operation reads no Recipe data.")
    public ResponseEntity<ApiResponse<Void>> retired() {
        return ResponseEntity.status(410).body(ApiResponse.error(410, "Recipe reference profile retired",
                Map.of("errorCode", "RECIPE_REFERENCE_PROFILE_RETIRED")));
    }

    @PostMapping("/internal/recipes/v2/reference-set")
    @Operation(operationId = "recipeOrderReferenceSetV2", summary = "Immutable complete or incomplete reference metadata; no stock instruction",
            security = @SecurityRequirement(name = "recipeReferenceService"))
    @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true, description = "Provisioned tenant scope; must match body.")
    @Parameter(name = "X-Branch-Id", in = ParameterIn.HEADER, required = true, description = "Provisioned branch scope; must match body.")
    public ApiResponse<RecipeReferenceService.ReferenceSet> getReferenceSet(
            @Valid @RequestBody RecipeReferenceService.Request request) {
        return ApiResponse.success(service.resolve(request, RecipeReferenceSecurity.require("RECIPE_ORDER_REFERENCE_READ")));
    }

    @ExceptionHandler(ReferenceFailure.class)
    public ResponseEntity<ApiResponse<Void>> rejected(ReferenceFailure failure) {
        return ResponseEntity.status(failure.status()).body(ApiResponse.error(failure.status(),
                "Recipe reference request rejected", Map.of("errorCode", failure.code())));
    }
}
