package com.bf.catalog.controller;

import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.security.RecipeProductReferenceSecurityConfig;
import com.bf.catalog.service.ProductService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Minimal Catalog projection for Recipe's legacy product-reference lookup. */
@RestController
@RequestMapping(RecipeProductReferenceSecurityConfig.ROOT)
@Tag(name = "Internal Product Reference", description = "Tenant-scoped product reference for recipe-service")
public class InternalProductReferenceController {
    private final ProductService productService;

    public InternalProductReferenceController(ProductService productService) {
        this.productService = productService;
    }

    public record ProductReference(UUID id, String productCode, String productName, String unit) {}

    @GetMapping(value = "/{productId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Read minimal product reference for Recipe",
            operationId = "readRecipeProductReference",
            security = @SecurityRequirement(name = "recipeProductReferenceService"),
            parameters = {
                    @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true,
                            description = "Must match the verified TENANT_ONLY service grant"),
                    @Parameter(name = "X-Request-Id", in = ParameterIn.HEADER, required = true,
                            description = "Unique request correlation UUID")
            })
    public ResponseEntity<ApiResponse<ProductReference>> getProductReference(@PathVariable UUID productId) {
        var principal = RecipeProductReferenceSecurityConfig.require();
        if (!principal.tenantId().equals(TenantContextHolder.requireTenantId())) {
            return ResponseEntity.status(403).body(ApiResponse.error(403, "Service scope rejected"));
        }
        ProductResponse product = productService.getProductById(productId);
        return ResponseEntity.ok(ApiResponse.success(new ProductReference(
                product.id(), product.productCode(), product.productName(), product.unit())));
    }
}
