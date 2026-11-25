package com.bf.catalog.controller;

import com.bf.catalog.config.OrderRoutingSecurityConfig;
import com.bf.catalog.service.RecipeOwnerQueryService;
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
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@SecurityScheme(name = "recipeOwnerService", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "opaque",
        description = "Dedicated Recipe service credential for CATALOG_RECIPE_OWNER_READ in its provisioned tenant/branch scope. HTTPS required.")
public class InternalRecipeOwnerController {
    private final RecipeReferenceOwnerQueryService query;

    public record Request(int schemaVersion, @NotNull UUID requestId, @NotNull UUID tenantId,
                          @NotNull UUID branchId, @NotNull UUID variantId,
                          @NotNull List<@NotNull UUID> optionItemIds) {}

    public record Context(int schemaVersion, UUID requestId, UUID tenantId, UUID branchId,
                          List<UUID> selectedOptionItemIds, RecipeOwnerQueryService.Owner owner) {}

    @PostMapping("/internal/catalog/v2/recipe-owner-context")
    @Operation(operationId = "recipeOwnerContextV2", summary = "Scoped Recipe owner context", security = @SecurityRequirement(name = "recipeOwnerService"))
    @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true, description = "Provisioned tenant scope; must match body.")
    @Parameter(name = "X-Branch-Id", in = ParameterIn.HEADER, required = true, description = "Provisioned branch scope; must match body.")
    public ApiResponse<Context> get(@Valid @RequestBody Request request) {
        var principal = OrderRoutingSecurityConfig.require("CATALOG_RECIPE_OWNER_READ");
        if (request.schemaVersion() != 2) throw new OwnerFailure(400, "INVALID_REFERENCE_REQUEST");
        if (!principal.tenantId().equals(request.tenantId()) || !principal.branchId().equals(request.branchId())) {
            throw new OwnerFailure(403, "SERVICE_SCOPE_FORBIDDEN");
        }
        var owner = query.get(request.variantId(), request.optionItemIds());
        return ApiResponse.success(new Context(2, request.requestId(), principal.tenantId(), principal.branchId(),
                List.copyOf(request.optionItemIds()), owner));
    }

    @ExceptionHandler({OwnerFailure.class, ResourceNotFoundException.class, BadRequestException.class,
            SalesQuoteSelectionService.InvalidMetadataException.class})
    public ResponseEntity<ApiResponse<Void>> rejected(RuntimeException failure) {
        int status = 503;
        String code = "REFERENCE_METADATA_INVALID";
        if (failure instanceof OwnerFailure ownerFailure) {
            status = ownerFailure.status;
            code = ownerFailure.code;
        } else if (failure instanceof ResourceNotFoundException) {
            status = 404;
            code = "REFERENCE_OWNER_NOT_FOUND";
        } else if (failure instanceof BadRequestException) {
            status = 400;
            code = "INVALID_REFERENCE_SELECTION";
        }
        return ResponseEntity.status(status).body(ApiResponse.error(status, "Recipe owner request rejected", Map.of("errorCode", code)));
    }

    private static final class OwnerFailure extends RuntimeException {
        private final int status;
        private final String code;
        private OwnerFailure(int status, String code) { super(code); this.status = status; this.code = code; }
    }
}
