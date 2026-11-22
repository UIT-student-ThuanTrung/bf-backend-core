package com.bf.catalog.internal.controller;

import com.bf.catalog.dto.request.BatchAvailabilityCheckRequest;
import com.bf.catalog.dto.request.BatchBranchAvailabilityRequest;
import com.bf.catalog.dto.request.UpdateBranchAvailabilityRequest;
import com.bf.catalog.dto.response.BatchAvailabilityCheckResponse;
import com.bf.catalog.dto.response.BranchAvailabilityResponse;
import com.bf.catalog.service.ProductService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@Hidden
@RestController
@RequestMapping("/internal/v1/catalog")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Catalog APIs", description = "APIs for internal microservice communication (US-12)")
public class InternalCatalogController {

    private final ProductService productService;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String expectedInternalSecret;

    private void validateSecret(String secret) {
        if (expectedInternalSecret != null && !expectedInternalSecret.isBlank()
                && !expectedInternalSecret.equals(secret)) {
            log.warn("[SECURITY ALERT] Rejecting unauthorized internal catalog request");
            throw new UnauthorizedException("Unauthorized: Missing or invalid internal secret");
        }
    }

    @Operation(summary = "Get product branch availability (Internal)")
    @GetMapping(value = "/products/{id}/branch-availability", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<BranchAvailabilityResponse>> getBranchAvailability(
            @PathVariable("id") UUID id,
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantIdHeader,
            @RequestParam(value = "branchId", required = false) UUID branchId) {

        validateSecret(internalSecret);

        if (tenantIdHeader != null && !TenantContextHolder.hasTenantId()) {
            TenantContextHolder.setTenantId(tenantIdHeader);
        }

        BranchAvailabilityResponse response = productService.getBranchAvailability(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Fetched branch availability"));
    }

    @Operation(summary = "Update product branch availability (Internal)")
    @PutMapping(value = "/products/{id}/branch-availability", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<BranchAvailabilityResponse>> updateBranchAvailability(
            @PathVariable("id") UUID id,
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantIdHeader,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @Valid @RequestBody UpdateBranchAvailabilityRequest request) {

        validateSecret(internalSecret);

        if (tenantIdHeader != null && !TenantContextHolder.hasTenantId()) {
            TenantContextHolder.setTenantId(tenantIdHeader);
        }

        BranchAvailabilityResponse response = productService.updateBranchAvailability(id, request, actorId);
        return ResponseEntity.ok(ApiResponse.success(response, "Updated branch availability"));
    }

    @Operation(summary = "Batch check product availability for branch (Internal)")
    @PostMapping(value = "/products/batch-availability-check", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<BatchAvailabilityCheckResponse>> batchCheckAvailability(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantIdHeader,
            @Valid @RequestBody BatchAvailabilityCheckRequest request) {

        validateSecret(internalSecret);

        if (tenantIdHeader != null && !TenantContextHolder.hasTenantId()) {
            TenantContextHolder.setTenantId(tenantIdHeader);
        }

        BatchAvailabilityCheckResponse response = productService.batchCheckAvailability(request);
        return ResponseEntity.ok(ApiResponse.success(response, "Batch checked availability"));
    }

    @Operation(summary = "Batch get product branch availability (Internal)")
    @PostMapping(value = "/products/batch-branch-availability", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<java.util.List<BranchAvailabilityResponse>>> batchGetBranchAvailability(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantIdHeader,
            @Valid @RequestBody BatchBranchAvailabilityRequest request) {

        validateSecret(internalSecret);

        if (tenantIdHeader != null && !TenantContextHolder.hasTenantId()) {
            TenantContextHolder.setTenantId(tenantIdHeader);
        }

        List<BranchAvailabilityResponse> response = productService.getBatchBranchAvailability(request);
        return ResponseEntity.ok(ApiResponse.success(response, "Batch fetched branch availability"));
    }
}
