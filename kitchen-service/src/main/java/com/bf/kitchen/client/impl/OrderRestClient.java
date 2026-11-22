package com.bf.kitchen.client.impl;

import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.client.OrderIntegrationClient;
import com.bf.kitchen.client.dto.DraftOrdersCheckClientResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Optional;
import java.util.UUID;

@Component
@Slf4j
public class OrderRestClient implements OrderIntegrationClient {

    private final RestClient restClient;

    public OrderRestClient(
            RestClient.Builder restClientBuilder,
            @Value("${services.order.url:http://localhost:8082}") String orderServiceUrl,
            @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}") String internalSecret) {
        this.restClient = restClientBuilder
                .baseUrl(orderServiceUrl)
                .defaultHeader("X-Internal-Secret", internalSecret)
                .build();
    }

    @Override
    public Optional<DraftOrdersCheckClientResponse> checkDraftOrders(UUID productId, UUID branchId) {
        UUID tenantId = TenantContextHolder.getTenantId();
        if (productId == null || tenantId == null || branchId == null) {
            return Optional.empty();
        }

        try {
            var requestSpec = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/internal/v1/orders/draft-items-check")
                            .queryParam("productId", productId)
                            .build())
                    .header("X-Tenant-Id", tenantId.toString())
                    .header("X-Branch-Id", branchId.toString());

            ApiResponse<DraftOrdersCheckClientResponse> response = requestSpec
                    .retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<DraftOrdersCheckClientResponse>>() {});

            return Optional.ofNullable(response != null ? response.data() : null);
        } catch (Exception ex) {
            log.warn("[ORDER REST CLIENT] Failed to check draft orders for product {}: {}",
                    productId, ex.getMessage());
            return Optional.empty();
        }
    }
}
