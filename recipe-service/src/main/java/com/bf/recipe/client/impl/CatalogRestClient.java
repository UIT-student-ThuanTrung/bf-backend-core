package com.bf.recipe.client.impl;

import com.bf.recipe.client.CatalogIntegrationClient;
import com.bf.recipe.client.dto.ProductDto;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.dto.ApiResponse;
import com.bf.recipe.exception.ServiceUnavailableException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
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

    private static final ParameterizedTypeReference<ApiResponse<ProductReferenceWireDto>> RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {};

    private final RestClient restClient;
    public CatalogRestClient(@Qualifier("recipeCatalogProductReferenceClient") RestClient restClient) {
        this.restClient = restClient;
    }

    private record ProductReferenceWireDto(UUID id, String productCode, String productName, String unit) {}

    @Override
    public Optional<ProductDto> findProductById(UUID productId) {
        if (productId == null) {
            return Optional.empty();
        }

        try {
            ApiResponse<ProductReferenceWireDto> envelope = restClient.get()
                    .uri("/internal/catalog/v1/recipe-product-reference/{productId}", productId)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (req, resp) -> {
                        if (resp.getStatusCode().value() == 404) {
                            throw HttpClientErrorException.create(resp.getStatusCode(), "Product not found",
                                    resp.getHeaders(), new byte[0], null);
                        }
                    })
                    .body(RESPONSE_TYPE);
            if (envelope == null || !envelope.success() || envelope.data() == null
                    || !productId.equals(envelope.data().id())
                    || envelope.data().productName() == null || envelope.data().productName().isBlank()
                    || envelope.data().productCode() == null || envelope.data().unit() == null) {
                throw new IllegalStateException("Catalog returned an invalid product reference");
            }
            ProductReferenceWireDto reference = envelope.data();
            return Optional.of(new ProductDto(reference.id(), reference.productCode(), reference.productName(),
                    null, reference.unit(), null));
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
            log.error("Timeout or connection failure calling Catalog Service: {}", ex.getMessage());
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

