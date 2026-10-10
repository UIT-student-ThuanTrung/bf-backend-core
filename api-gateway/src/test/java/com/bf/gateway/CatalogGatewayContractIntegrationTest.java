package com.bf.gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "stubrunner.ids=com.bf:catalog-service:+:stubs:8081",
                "stubrunner.stubs-mode=LOCAL",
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
                .build();
    }

    @Test
    @DisplayName("Consumer Test: API Gateway routes GET /api/v1/products/1 to Catalog Service Stub and returns valid response")
    public void testGetProductDetailThroughGatewayStub() {
        webTestClient.get()
                .uri("/api/v1/products/1")
                .accept(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.id").isEqualTo(1)
                .jsonPath("$.name").isEqualTo("Special Pho Bo")
                .jsonPath("$.price").isEqualTo(65000.0)
                .jsonPath("$.status").isEqualTo("AVAILABLE")
                .jsonPath("$.description").isEqualTo("Traditional Vietnamese beef noodle soup");
    }
}
