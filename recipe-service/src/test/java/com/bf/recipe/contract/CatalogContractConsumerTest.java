package com.bf.recipe.contract;

import com.bf.recipe.client.dto.ProductDto;
import com.bf.recipe.client.impl.CatalogRestClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("Contract Consumer Test: Tương thích hợp đồng dữ liệu giữa recipe-service và catalog-service")
class CatalogContractConsumerTest {

    private CatalogRestClient catalogRestClient;
    private MockRestServiceServer mockServer;

    private static final String BASE_URL = "http://localhost:8081";

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
        catalogRestClient = new CatalogRestClient(builder, BASE_URL);
    }

    @Test
    @DisplayName("Khớp hợp đồng Consumer-Producer với catalog-service (find_product_by_id)")
    void shouldMatchCatalogContractSpecification() {
        UUID productId = UUID.fromString("c1387d7b-2e94-4d1a-9860-eecab100914a");

        // Payload mô phỏng chuẩn xác contract từ catalog-service:
        // contracts/catalog/find_product_by_id.groovy
        String contractResponseBody = """
                {
                    "id": "%s",
                    "name": "Special Pho Bo",
                    "price": 65000.0,
                    "status": "AVAILABLE",
                    "description": "Traditional Vietnamese beef noodle soup"
                }
                """.formatted(productId);

        mockServer.expect(requestTo(BASE_URL + "/api/v1/products/" + productId))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(contractResponseBody, MediaType.APPLICATION_JSON));

        Optional<ProductDto> resultOpt = catalogRestClient.findProductById(productId);

        mockServer.verify();
        assertThat(resultOpt).isPresent();

        ProductDto product = resultOpt.get();
        assertThat(product.id()).isEqualTo(productId);
        assertThat(product.name()).isEqualTo("Special Pho Bo");
        assertThat(product.price()).isEqualByComparingTo(new BigDecimal("65000.0"));
        assertThat(product.status()).isEqualTo("AVAILABLE");
    }
}

