package com.bf.table.client.impl;

import com.bf.common.dto.ApiResponse;
import com.bf.table.client.TableIntegrationClient;
import com.bf.table.dto.request.InternalTableSyncRequest;
import com.bf.table.dto.response.DiningTableResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Optional;
import java.util.UUID;

@Component
@Slf4j
public class TableRestClient implements TableIntegrationClient {

    private final RestClient restClient;

    public TableRestClient(
            RestClient.Builder restClientBuilder,
            @Value("${services.table.url:http://localhost:8085}") String tableServiceUrl,
            @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}") String internalSecret) {
        this.restClient = restClientBuilder
                .baseUrl(tableServiceUrl)
                .defaultHeader("X-Internal-Secret", internalSecret)
                .build();
    }

    @Override
    public Optional<DiningTableResponse> syncTableStatus(UUID tableId, InternalTableSyncRequest request) {
        if (tableId == null || request == null) {
            return Optional.empty();
        }

        try {
            ApiResponse<DiningTableResponse> response = restClient.put()
                    .uri("/internal/v1/tables/{id}/sync-status", tableId)
                    .body(request)
                    .retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<DiningTableResponse>>() {});

            return Optional.ofNullable(response != null ? response.data() : null);
        } catch (Exception ex) {
            log.error("[TABLE REST CLIENT] Failed to sync table status for {}: {}", tableId, ex.getMessage());
            return Optional.empty();
        }
    }
}
