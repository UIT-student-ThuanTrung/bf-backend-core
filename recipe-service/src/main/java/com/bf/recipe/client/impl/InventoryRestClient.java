package com.bf.recipe.client.impl;

import com.bf.recipe.client.InventoryIntegrationClient;
import com.bf.recipe.client.dto.RawMaterialDto;
import com.bf.recipe.exception.ResourceNotFoundException;
import com.bf.recipe.exception.ServiceUnavailableException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.Optional;
import java.util.UUID;

@Component
@Slf4j
public class InventoryRestClient implements InventoryIntegrationClient {

    private final RestClient restClient;
    private final String inventoryServiceUrl;

    public InventoryRestClient(RestClient.Builder restClientBuilder,
                               @Value("${services.inventory.url:http://localhost:8085}") String inventoryServiceUrl) {
        this.inventoryServiceUrl = inventoryServiceUrl;
        this.restClient = restClientBuilder.baseUrl(inventoryServiceUrl).build();
    }

    @Override
    public Optional<RawMaterialDto> findRawMaterialById(UUID rawMaterialId) {
        if (rawMaterialId == null) {
            return Optional.empty();
        }

        try {
            RawMaterialDto material = restClient.get()
                    .uri("/api/v1/raw-materials/{id}", rawMaterialId)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (req, resp) -> {
                        if (resp.getStatusCode().value() == 404) {
                            throw new HttpClientErrorException(resp.getStatusCode(), "Raw material not found");
                        }
                    })
                    .body(RawMaterialDto.class);

            return Optional.ofNullable(material);
        } catch (HttpClientErrorException.NotFound ex) {
            log.debug("Raw material not found in Inventory Service: {}", rawMaterialId);
            return Optional.empty();
        } catch (HttpClientErrorException ex) {
            if (ex.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            log.error("Client error calling Inventory Service: {}", ex.getMessage());
            throw new ServiceUnavailableException("Lỗi giao tiếp với Inventory Service: " + ex.getMessage(), ex);
        } catch (ResourceAccessException ex) {
            log.error("Timeout or connection failure calling Inventory Service at {}: {}", inventoryServiceUrl, ex.getMessage());
            throw new ServiceUnavailableException("Dịch vụ Inventory hiện không khả dụng (kết nối thất bại hoặc timeout).", ex);
        } catch (Exception ex) {
            log.error("Unexpected error calling Inventory Service: {}", ex.getMessage(), ex);
            throw new ServiceUnavailableException("Lỗi không mong muốn khi kết nối tới Inventory Service: " + ex.getMessage(), ex);
        }
    }

    @Override
    public RawMaterialDto getRawMaterialByIdOrThrow(UUID rawMaterialId) {
        return findRawMaterialById(rawMaterialId)
                .orElseThrow(() -> new ResourceNotFoundException("Nguyên liệu thô không tồn tại trong kho (ID: " + rawMaterialId + ")"));
    }
}

