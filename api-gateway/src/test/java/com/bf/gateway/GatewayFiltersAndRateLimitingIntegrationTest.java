package com.bf.gateway;

import com.bf.gateway.ratelimit.RedisTokenBucketRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "stubrunner.ids=com.bf:catalog-service:+:stubs:8081",
                "stubrunner.stubs-mode=LOCAL",
                "gateway.auth.enabled=false",
                "gateway.rate-limit.replenish-rate=5",
                "gateway.rate-limit.burst-capacity=5"
        }
)
@AutoConfigureStubRunner
@Import(UnavailableRedisTestConfiguration.class)
public class GatewayFiltersAndRateLimitingIntegrationTest {

    private static final String PRODUCT_DETAIL_URI = "/api/v1/products/f5a6b7c8-7c2b-4c71-a7a3-e857f2a35344";

    @LocalServerPort
    private int port;

    @Autowired
    private RedisTokenBucketRateLimiter rateLimiter;

    private WebTestClient webTestClient;

    @BeforeEach
    public void setup() {
        this.webTestClient = WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(30))
                .build();
    }

    @Test
    @DisplayName("Filter Test 1: Sinh mới X-Request-Id khi client không truyền lên")
    public void testCorrelationIdGeneratedWhenMissing() {
        webTestClient.get()
                .uri(PRODUCT_DETAIL_URI)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().value("X-Request-Id", val -> {
                    assertThat(val).isNotNull().isNotBlank();
                    assertThat(val).matches("^[0-9a-fA-F-]{36}$");
                });
    }

    @Test
    @DisplayName("Filter Test 2: Giữ nguyên X-Request-Id nếu client đã cung cấp")
    public void testCorrelationIdPreservedWhenPresent() {
        String customId = "trace-client-custom-99999";
        webTestClient.get()
                .uri(PRODUCT_DETAIL_URI)
                .header("X-Request-Id", customId)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Request-Id", customId);
    }

    @Test
    @DisplayName("Filter Test 3: Chặn request chứa Path Traversal với HTTP 400")
    public void testBlockedPathTraversalReturns400() {
        webTestClient.get()
                .uri("/api/v1/products/../secret")
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    @DisplayName("Filter Test 4: Chặn header chứa Malicious Script / Injection với HTTP 400")
    public void testBlockedMaliciousHeaderInjectionReturns400() {
        webTestClient.get()
                .uri("/api/v1/products/1")
                .header("X-Test-Payload", "<script>alert('xss')</script>")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.message").value(msg -> assertThat(msg.toString()).contains("malicious pattern"));
    }

    @Test
    @DisplayName("Filter Test 5: Chặn client bị đưa vào Blacklist với HTTP 403")
    public void testBlockedClientReturns403() {
        webTestClient.get()
                .uri("/api/v1/products/1")
                .header("X-Blocked-Client", "true")
                .exchange()
                .expectStatus().isForbidden()
                .expectBody()
                .jsonPath("$.status").isEqualTo(403)
                .jsonPath("$.error").isEqualTo("Forbidden")
                .jsonPath("$.message").value(msg -> assertThat(msg.toString()).contains("Client identifier has been blocked"));
    }

    @Test
    @DisplayName("Filter Test 6: Chặn request POST có body nhưng thiếu Content-Type với HTTP 400")
    public void testMissingContentTypeOnPostWithBodyReturns400() {
        webTestClient.post()
                .uri("/api/v1/products")
                .body((outputMessage, context) -> {
                    byte[] bytes = "{\"name\":\"Product\"}".getBytes(StandardCharsets.UTF_8);
                    DataBuffer buffer = outputMessage.bufferFactory().wrap(bytes);
                    outputMessage.getHeaders().setContentLength(bytes.length);
                    outputMessage.getHeaders().remove(HttpHeaders.CONTENT_TYPE);
                    return outputMessage.writeWith(Mono.just(buffer));
                })
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.message").value(msg -> assertThat(msg.toString()).contains("Content-Type"));
    }

    @Test
    @DisplayName("Filter Test 7: Chặn payload vượt quá 10MB với HTTP 413 Payload Too Large")
    public void testPayloadTooLargeReturns413() {
        byte[] largePayload = new byte[11 * 1024 * 1024]; // 11MB
        webTestClient.post()
                .uri("/api/v1/products")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(largePayload)
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.CONTENT_TOO_LARGE)
                .expectBody()
                .jsonPath("$.status").isEqualTo(413)
                .jsonPath("$.error").isEqualTo("Content Too Large");
    }

    @Test
    @DisplayName("Rate Limit Test 8: Đính kèm đầy đủ Rate Limiting Headers khi request hợp lệ")
    public void testRateLimitingHeadersPresentOnAllowedRequest() {
        webTestClient.get()
                .uri(PRODUCT_DETAIL_URI)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-RateLimit-Replenish-Rate")
                .expectHeader().exists("X-RateLimit-Burst-Capacity")
                .expectHeader().exists("X-RateLimit-Remaining");
    }

    @Test
    @DisplayName("Rate Limit Test 9: Vượt ngưỡng Token Bucket trả về HTTP 429 Too Many Requests")
    public void testRateLimitingExceededReturns429() {
        long originalCapacity = rateLimiter.getBurstCapacity();
        long originalReplenishRate = rateLimiter.getReplenishRate();
        String testIp = "192.168.10.25";
        int capacity = 3;

        // Redis is unavailable in this fixture. Disable refill on the local bucket for this burst test.
        rateLimiter.setBurstCapacity(capacity);
        rateLimiter.setReplenishRate(0);
        try {
            for (int i = 0; i < capacity; i++) {
                webTestClient.get()
                        .uri(PRODUCT_DETAIL_URI)
                        .header("X-Forwarded-For", testIp)
                        .exchange()
                        .expectStatus().isOk()
                        .expectHeader().valueEquals("X-RateLimit-Remaining", String.valueOf(capacity - i - 1));
            }

            webTestClient.get()
                    .uri(PRODUCT_DETAIL_URI)
                    .header("X-Forwarded-For", testIp)
                    .exchange()
                    .expectStatus().isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
                    .expectHeader().valueEquals("X-RateLimit-Remaining", "0")
                    .expectHeader().exists("Retry-After")
                    .expectBody()
                    .jsonPath("$.error").isEqualTo("Too Many Requests")
                    .jsonPath("$.message").value(message -> assertThat(message.toString()).contains("Rate limit exceeded"));
        } finally {
            rateLimiter.setBurstCapacity(originalCapacity);
            rateLimiter.setReplenishRate(originalReplenishRate);
        }
    }
}

