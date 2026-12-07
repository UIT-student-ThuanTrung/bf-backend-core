package com.bf.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.bf.gateway.security.AccessVerificationClient;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"gateway.auth.enabled=true", "gateway.internal-secret=ocr-route-test-secret"}
)
@Import(UnavailableRedisTestConfiguration.class)
class BillOcrGatewayIntegrationTest {

    private static final String OCR_PATH = "/api/v1/ai/bill-ocr";
    private static final String POC_PATH = "/api/v1/ai/poc/gemini/health";
    private static final String TENANT = "11111111-1111-1111-1111-111111111111";
    private static final MediaType MULTIPART = MediaType.parseMediaType("multipart/form-data; boundary=ocr-test");
    private static final String MULTIPART_BODY = """
            --ocr-test\r
            Content-Disposition: form-data; name="file"; filename="bill.png"\r
            Content-Type: image/png\r
            \r
            sample-image-bytes\r
            --ocr-test--\r
            """;

    private static final AtomicReference<ForwardedRequest> REQUEST = new AtomicReference<>();
    private static final HttpServer UPSTREAM = startUpstream();

    @LocalServerPort
    private int port;

    @MockitoBean
    private ReactiveJwtDecoder decoder;

    @MockitoBean
    private AccessVerificationClient verification;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("AI_SERVICE_URL", BillOcrGatewayIntegrationTest::upstreamUrl);
        registry.add("INVENTORY_SERVICE_URL", BillOcrGatewayIntegrationTest::upstreamUrl);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
    }

    @Test
    void removesTheReviewPageAndAllowsOcrPreflightFromTheFrontendOrigin() {
        var client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        client.get().uri("/bill-receipt/index.html").exchange()
                .expectStatus().isNotFound();
        client.options().uri(OCR_PATH)
                .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3000");
    }

    @Test
    void forwardsOnlyAuthorizedOcrPostWithSanitizedHeadersAndUnmodifiedMultipartBody() {
        var jwt = Jwt.withTokenValue("ocr-token")
                .header("alg", "RS256")
                .subject("test-user")
                .claim("tenant_id", TENANT)
                .claim("role", "STOREKEEPER")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(120))
                .build();
        when(decoder.decode("ocr-token")).thenReturn(Mono.just(jwt));
        when(verification.verifyUntil("ocr-token", "POST", OCR_PATH))
                .thenAnswer(call -> Mono.just(System.nanoTime() + TimeUnit.SECONDS.toNanos(5)));

        var client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        client.get().uri("/v3/api-docs/inventory-service").exchange().expectStatus().isNoContent();
        client.post().uri(OCR_PATH).exchange().expectStatus().isUnauthorized();
        assertThat(REQUEST.get()).isNull();

        client.post().uri(OCR_PATH)
                .headers(headers -> headers.setBearerAuth("ocr-token"))
                .header("X-Tenant-Id", "forged")
                .header("X-Internal-Secret", "forged")
                .contentType(MULTIPART)
                .bodyValue(MULTIPART_BODY)
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.success").isEqualTo(true);
        assertThat(REQUEST.get()).isEqualTo(new ForwardedRequest(
                "Bearer ocr-token", TENANT, "ocr-route-test-secret", MULTIPART_BODY));

        client.get().uri(POC_PATH)
                .headers(headers -> headers.setBearerAuth("ocr-token"))
                .exchange().expectStatus().isNotFound();
    }

    private static String upstreamUrl() {
        return "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
    }

    private static HttpServer startUpstream() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v3/api-docs", exchange -> {
                try (exchange) {
                    exchange.sendResponseHeaders(204, -1);
                }
            });
            server.createContext(OCR_PATH, exchange -> {
                try (exchange) {
                    var headers = exchange.getRequestHeaders();
                    REQUEST.set(new ForwardedRequest(
                            headers.getFirst("Authorization"),
                            headers.getFirst("X-Tenant-Id"),
                            headers.getFirst("X-Internal-Secret"),
                            new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                    byte[] body = "{\"success\":true}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record ForwardedRequest(String authorization, String tenant, String secret, String body) {
    }
}
