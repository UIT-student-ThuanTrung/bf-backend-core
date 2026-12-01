package com.bf.recipe.contract;

import com.bf.recipe.client.dto.ProductDto;
import com.bf.recipe.client.impl.CatalogRestClient;
import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("Contract Consumer Test: Tương thích hợp đồng dữ liệu giữa recipe-service và catalog-service")
class CatalogContractConsumerTest {

    private CatalogRestClient catalogRestClient;
    private MockRestServiceServer mockServer;

    private static final String BASE_URL = "http://localhost:8081";
    private static final String FIXTURE_CREDENTIAL = "b".repeat(43);
    private static final UUID FIXTURE_TENANT = UUID.fromString("22222222-2222-4222-8222-222222222222");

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
        catalogRestClient = new CatalogRestClient(builder.baseUrl(BASE_URL).build());
    }

    @AfterEach
    void tearDown() { TenantContextHolder.clear(); }

    @Test
    @DisplayName("Khớp hợp đồng Consumer-Producer với catalog-service (find_product_by_id)")
    void shouldMatchCatalogContractSpecification() {
        UUID productId = UUID.fromString("c1387d7b-2e94-4d1a-9860-eecab100914a");

        // Payload mô phỏng chuẩn xác contract từ catalog-service:
        // contracts/catalog/find_product_by_id.groovy
        String contractResponseBody = """
                {"success":true,"code":200,"message":"Success","data":{
                  "id":"%s","productCode":"P-01","productName":"Special Pho Bo","unit":"portion"
                },"timestamp":"2026-01-01T00:00:00Z"}
                """.formatted(productId);

        mockServer.expect(requestTo(BASE_URL + "/internal/catalog/v1/recipe-product-reference/" + productId))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + FIXTURE_CREDENTIAL))
                .andExpect(header("X-Tenant-Id", FIXTURE_TENANT.toString()))
                .andRespond(withSuccess(contractResponseBody, MediaType.APPLICATION_JSON));

        Optional<ProductDto> resultOpt = catalogRestClient.findProductById(productId);

        mockServer.verify();
        assertThat(resultOpt).isPresent();

        ProductDto product = resultOpt.get();
        assertThat(product.id()).isEqualTo(productId);
        assertThat(product.name()).isEqualTo("Special Pho Bo");
        assertThat(product.productCode()).isEqualTo("P-01");
        assertThat(product.unit()).isEqualTo("portion");
        assertThat(product.price()).isNull();
        assertThat(product.status()).isNull();
    }
}

