package com.bf.catalog.internal.controller;

import com.bf.catalog.dto.request.RecipeOwnerContextRequest;
import com.bf.catalog.dto.response.RecipeOwnerContext;
import com.bf.catalog.exception.RecipeOwnerFailure;
import com.bf.catalog.config.OrderRoutingSecurityConfig;
import com.bf.catalog.service.RecipeReferenceOwnerQueryService;
import com.bf.catalog.service.SalesQuoteSelectionService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@SecurityScheme(name = "recipeOwnerService", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "opaque",
        description = "Dedicated Recipe service credential scoped to a tenant and branch. HTTPS required.")
public class InternalRecipeOwnerController {
    private final RecipeReferenceOwnerQueryService query;

    @PostMapping("/internal/catalog/v2/recipe-owner-context")
    @Operation(operationId = "recipeOwnerContextV2", summary = "Scoped Recipe owner context",
            security = @SecurityRequirement(name = "recipeOwnerService"))
    @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true,
            description = "Provisioned tenant scope; must match body.")
    @Parameter(name = "X-Branch-Id", in = ParameterIn.HEADER, required = true,
            description = "Provisioned branch scope; must match body.")
    public ResponseEntity<ApiResponse<RecipeOwnerContext>> get(@Valid @RequestBody RecipeOwnerContextRequest request) {
        var principal = OrderRoutingSecurityConfig.require("CATALOG_RECIPE_OWNER_READ");
        if (request.schemaVersion() != 2) {
            throw new RecipeOwnerFailure(400, "INVALID_REFERENCE_REQUEST");
        }
        if (!principal.tenantId().equals(request.tenantId()) || !principal.branchId().equals(request.branchId())) {
            throw new RecipeOwnerFailure(403, "SERVICE_SCOPE_FORBIDDEN");
        }
        var owner = query.get(request.variantId(), request.optionItemIds());
        RecipeOwnerContext response = new RecipeOwnerContext(2, request.requestId(), principal.tenantId(),
                principal.branchId(), List.copyOf(request.optionItemIds()), owner);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @ExceptionHandler({RecipeOwnerFailure.class, ResourceNotFoundException.class, BadRequestException.class,
            SalesQuoteSelectionService.InvalidMetadataException.class})
    public ResponseEntity<ApiResponse<Void>> rejected(RuntimeException failure) {
        int status = 503;
        String code = "REFERENCE_METADATA_INVALID";
        if (failure instanceof RecipeOwnerFailure ownerFailure) {
            status = ownerFailure.status();
            code = ownerFailure.getMessage();
        } else if (failure instanceof ResourceNotFoundException) {
            status = 404;
            code = "REFERENCE_OWNER_NOT_FOUND";
        } else if (failure instanceof BadRequestException) {
            status = 400;
            code = "INVALID_REFERENCE_SELECTION";
        }
        return ResponseEntity.status(status)
                .body(ApiResponse.error(status, "Recipe owner request rejected", Map.of("errorCode", code)));
    }
}
