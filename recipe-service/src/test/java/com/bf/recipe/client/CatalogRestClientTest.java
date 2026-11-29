package com.bf.recipe.client;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.recipe.client.dto.ProductDto;
import com.bf.recipe.client.impl.CatalogRestClient;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.recipe.exception.ServiceUnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Optional;
import java.util.UUID;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;

@DisplayName("Unit Test: CatalogRestClient - Tích hợp liên dịch vụ với catalog-service")
class CatalogRestClientTest {

    private MockRestServiceServer mockServer;
    private CatalogRestClient catalogClient;
    private static final String BASE_URL = "http://catalog-service";
    private static final String FIXTURE_CREDENTIAL = "a".repeat(43);
    private static final UUID FIXTURE_TENANT = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(FIXTURE_TENANT);
        RestClient.Builder builder = RestClient.builder();
        builder.requestInterceptor((request, body, execution) -> {
            request.getHeaders().setBearerAuth(FIXTURE_CREDENTIAL);
            request.getHeaders().set("X-Tenant-Id", TenantContextHolder.requireTenantId().toString());
            request.getHeaders().set("X-Request-Id", UUID.randomUUID().toString());
            return execution.execute(request, body);
        });
        mockServer = MockRestServiceServer.bindTo(builder).build();
        catalogClient = new CatalogRestClient(builder.baseUrl(BASE_URL).build());
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("CATALOG-01: Tra cứu thành công (200 OK) và tự động đính kèm header X-Tenant-Id")
    void findProductById_ReturnsProduct_WhenFound() {
        UUID tenantId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        String jsonResponse = String.format("""
                {"success":true,"code":200,"message":"Success","data":{
                    "id":"%s","productCode":"TS-OLONG","productName":"Tea","unit":"Ly"
                },"timestamp":"2026-01-01T00:00:00Z"}
                """, productId);

        mockServer.expect(requestTo(BASE_URL + "/internal/catalog/v1/recipe-product-reference/" + productId))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + FIXTURE_CREDENTIAL))
                .andExpect(header("X-Tenant-Id", tenantId.toString()))
                .andRespond(withSuccess(jsonResponse, MediaType.APPLICATION_JSON));

        Optional<ProductDto> resultOpt = catalogClient.findProductById(productId);

        assertThat(resultOpt).isPresent();
        ProductDto product = resultOpt.get();
        assertThat(product.id()).isEqualTo(productId);
        assertThat(product.productCode()).isEqualTo("TS-OLONG");
        assertThat(product.name()).isEqualTo("Tea");
        assertThat(product.unit()).isEqualTo("Ly");

        mockServer.verify();
    }

    @Test
    @DisplayName("CATALOG-02: Trả về Optional.empty() khi món ăn không tồn tại (404 Not Found)")
    void findProductById_ReturnsEmpty_WhenNotFound() {
        UUID productId = UUID.randomUUID();

        mockServer.expect(requestTo(BASE_URL + "/internal/catalog/v1/recipe-product-reference/" + productId))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        Optional<ProductDto> result = catalogClient.findProductById(productId);

        assertThat(result).isEmpty();
        mockServer.verify();
    }

    @Test
    @DisplayName("CATALOG-03: getProductByIdOrThrow ném ResourceNotFoundException khi 404")
    void getProductByIdOrThrow_ThrowsResourceNotFoundException_WhenNotFound() {
        UUID productId = UUID.randomUUID();

        mockServer.expect(requestTo(BASE_URL + "/internal/catalog/v1/recipe-product-reference/" + productId))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> catalogClient.getProductByIdOrThrow(productId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Món bán không tồn tại trong thực đơn");

        mockServer.verify();
    }

    @Test
    @DisplayName("CATALOG-04: Ném ServiceUnavailableException khi catalog-service trả về lỗi 500")
    void findProductById_ThrowsServiceUnavailableException_WhenServerError() {
        UUID productId = UUID.randomUUID();

        mockServer.expect(requestTo(BASE_URL + "/internal/catalog/v1/recipe-product-reference/" + productId))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> catalogClient.findProductById(productId))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessageContaining("Catalog Service");

        mockServer.verify();
    }

    @Test
    void findProductById_FailsClosed_ForMalformedUnauthorizedUnavailableAndTransportFailure() {
        UUID productId = UUID.randomUUID();
        String path = BASE_URL + "/internal/catalog/v1/recipe-product-reference/" + productId;
        mockServer.expect(requestTo(path)).andRespond(withSuccess(
                "{\"success\":true,\"data\":{\"id\":\"" + UUID.randomUUID() + "\",\"productName\":\"Tea\"}}",
                MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(path)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        mockServer.expect(requestTo(path)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        mockServer.expect(requestTo(path)).andRespond(withException(new IOException("connection refused")));

        for (int attempt = 0; attempt < 4; attempt++) {
            assertThatThrownBy(() -> catalogClient.findProductById(productId))
                    .isInstanceOf(ServiceUnavailableException.class);
        }
        mockServer.verify();
    }

    @Test
    @DisplayName("CATALOG-05: Trả về Optional.empty() ngay lập tức nếu productId là null")
    void findProductById_ReturnsEmpty_WhenProductIdIsNull() {
        Optional<ProductDto> result = catalogClient.findProductById(null);
        assertThat(result).isEmpty();
    }
}

