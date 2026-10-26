package com.bf.recipe.client.impl;

import com.bf.recipe.client.CatalogIntegrationClient;
import com.bf.recipe.client.dto.ProductDto;
import com.bf.common.exception.ResourceNotFoundException;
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
public class CatalogRestClient implements CatalogIntegrationClient {

    private final RestClient restClient;
    private final String catalogServiceUrl;

    public CatalogRestClient(RestClient.Builder restClientBuilder,
                             @Value("${services.catalog.url:http://localhost:8081}") String catalogServiceUrl) {
        this.catalogServiceUrl = catalogServiceUrl;
        this.restClient = restClientBuilder.baseUrl(catalogServiceUrl).build();
    }

    @Override
    public Optional<ProductDto> findProductById(UUID productId) {
        if (productId == null) {
            return Optional.empty();
        }

        try {
            ProductDto product = restClient.get()
                    .uri("/api/v1/products/{id}", productId)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (req, resp) -> {
                        if (resp.getStatusCode().value() == 404) {
                            throw new HttpClientErrorException(resp.getStatusCode(), "Product not found");
                        }
                    })
                    .body(ProductDto.class);

            return Optional.ofNullable(product);
        } catch (HttpClientErrorException.NotFound ex) {
            log.debug("Product not found in Catalog Service: {}", productId);
            return Optional.empty();
        } catch (HttpClientErrorException ex) {
            if (ex.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            log.error("Client error calling Catalog Service: {}", ex.getMessage());
            throw new ServiceUnavailableException("Lỗi giao tiếp với Catalog Service: " + ex.getMessage(), ex);
        } catch (ResourceAccessException ex) {
            log.error("Timeout or connection failure calling Catalog Service at {}: {}", catalogServiceUrl, ex.getMessage());
            throw new ServiceUnavailableException("Dịch vụ Catalog hiện không khả dụng (kết nối thất bại hoặc timeout).", ex);
        } catch (Exception ex) {
            log.error("Unexpected error calling Catalog Service: {}", ex.getMessage(), ex);
            throw new ServiceUnavailableException("Lỗi không mong muốn khi kết nối tới Catalog Service: " + ex.getMessage(), ex);
        }
    }

    @Override
    public ProductDto getProductByIdOrThrow(UUID productId) {
        return findProductById(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Món bán không tồn tại trong thực đơn (ID: " + productId + ")"));
    }
}

