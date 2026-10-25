package com.bf.gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.time.Duration;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "stubrunner.ids=com.bf:catalog-service:+:stubs:8081",
                "stubrunner.stubs-mode=LOCAL",
                "gateway.auth.enabled=false",
                "logging.level.org.springframework.cloud.gateway=TRACE",
                "logging.level.org.springframework.web.reactive=DEBUG"
        }
)
@AutoConfigureStubRunner
public class CatalogGatewayContractIntegrationTest {

    @LocalServerPort
    private int port;

    private WebTestClient webTestClient;

    @BeforeEach
    public void setup() {
        this.webTestClient = WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(30))
                .build();
    }

    @Test
    @DisplayName("Consumer Test: API Gateway routes GET /api/v1/products/{id} to Catalog Service Stub and returns valid response")
    public void testGetProductDetailThroughGatewayStub() {
        webTestClient.get()
                .uri("/api/v1/products/f5a6b7c8-7c2b-4c71-a7a3-e857f2a35344")
                .header("X-Tenant-Id", "e27bb998-7c2b-4c71-a7a3-e857f2a35349")
                .accept(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.success").isEqualTo(true)
                .jsonPath("$.code").isEqualTo(200)
                .jsonPath("$.data.id").isEqualTo("f5a6b7c8-7c2b-4c71-a7a3-e857f2a35344")
                .jsonPath("$.data.tenantId").isEqualTo("e27bb998-7c2b-4c71-a7a3-e857f2a35349")
                .jsonPath("$.data.productCode").isEqualTo("SP-TRASUATAC")
                .jsonPath("$.data.productName").isEqualTo("Trà sữa Tắc")
                .jsonPath("$.data.price").isEqualTo(35000.0)
                .jsonPath("$.data.status").isEqualTo("ACTIVE");
    }
}
