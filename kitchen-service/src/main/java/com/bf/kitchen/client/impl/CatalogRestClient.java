package com.bf.kitchen.client.impl;

import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.client.CatalogIntegrationClient;
import com.bf.kitchen.client.dto.BranchAvailabilityClientDto;
import com.bf.kitchen.client.dto.UpdateBranchAvailabilityClientRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Optional;
import java.util.UUID;

@Component
@Slf4j
public class CatalogRestClient implements CatalogIntegrationClient {

    private final RestClient restClient;

    public CatalogRestClient(
            RestClient.Builder restClientBuilder,
            @Value("${services.catalog.url:http://localhost:8081}") String catalogServiceUrl,
            @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}") String internalSecret) {
        this.restClient = restClientBuilder
                .baseUrl(catalogServiceUrl)
                .defaultHeader("X-Internal-Secret", internalSecret)
                .build();
    }

    @Override
    public Optional<BranchAvailabilityClientDto> updateBranchAvailability(
            UUID productId, UUID branchId, UpdateBranchAvailabilityClientRequest request) {

        UUID tenantId = TenantContextHolder.getTenantId();
        if (productId == null || tenantId == null) {
            log.warn("[CATALOG REST CLIENT] updateBranchAvailability missing productId or tenantId");
            return Optional.empty();
        }

        try {
            var requestSpec = restClient.put()
                    .uri("/internal/v1/catalog/products/{id}/branch-availability", productId)
                    .header("X-Tenant-Id", tenantId.toString())
                    .body(request);

            if (branchId != null) {
                requestSpec.header("X-Branch-Id", branchId.toString());
            }

            ApiResponse<BranchAvailabilityClientDto> response = requestSpec
                    .retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<BranchAvailabilityClientDto>>() {});

            return Optional.ofNullable(response != null ? response.data() : null);
        } catch (Exception ex) {
            log.error("[CATALOG REST CLIENT ERROR] Failed to update branch availability for product {}: {}",
                    productId, ex.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<BranchAvailabilityClientDto> getBranchAvailability(UUID productId, UUID branchId) {
        UUID tenantId = TenantContextHolder.getTenantId();
        if (productId == null || tenantId == null) {
            return Optional.empty();
        }

        try {
            var requestSpec = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/api/v1/products/{id}/branch-availability")
                            .queryParam("branchId", branchId)
                            .build(productId))
                    .header("X-Tenant-Id", tenantId.toString());

            ApiResponse<BranchAvailabilityClientDto> response = requestSpec
                    .retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<BranchAvailabilityClientDto>>() {});

            return Optional.ofNullable(response != null ? response.data() : null);
        } catch (Exception ex) {
            log.warn("[CATALOG REST CLIENT] Failed to fetch branch availability for product {}: {}",
                    productId, ex.getMessage());
            return Optional.empty();
        }
    }
}
