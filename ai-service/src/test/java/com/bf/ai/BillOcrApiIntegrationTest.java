package com.bf.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;

import com.bf.ai.ocr.BillOcrPocService;
import com.bf.ai.service.impl.OcrRolloutPolicy;
import com.bf.common.multitenancy.TenantContextHolder;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BillOcrApiIntegrationTest {

    private static final String SECRET = "phase-one-integration-secret";
    private static final String TENANT_A = "11111111-1111-1111-1111-111111111111";
    private static final String TENANT_B = "22222222-2222-2222-2222-222222222222";
    private static final String BOUNDARY = "bill-ocr-test-boundary";

    private static final String PARTIAL_BILL = """
            {"supplierName":"Sample supplier","totalAmount":85000,
             "lines":[{"rawName":"Coffee","quantity":2,"lineTotal":80000}]}
            """;

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final RSAKey SIGNING_KEY = signingKey();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicReference<StubResponse> RESPONSE = new AtomicReference<>();
    private static final HttpServer UPSTREAM = startUpstream();

    @LocalServerPort
    private int port;

    @MockitoSpyBean
    private BillOcrPocService pipeline;

    @MockitoSpyBean
    private OcrRolloutPolicy policy;

    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("ai.ocr.gateway-secret", () -> SECRET);
        registry.add("ai.ocr.rollout.enabled", () -> true);
        registry.add("ai.ocr.rollout.allow-all-tenants", () -> true);
        registry.add("ai.ocr.rollout.daily-tenant-limit", () -> 0);
        registry.add("ai.gemini.api-key", () -> "fixture-key");
        registry.add("ai.gemini.base-url", BillOcrApiIntegrationTest::upstreamUrl);
        registry.add("ai.gemini.model", () -> "test-server-model");
        registry.add("ai.gemini.read-timeout-seconds", () -> "5");
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> upstreamUrl() + "/jwks");
    }

    @BeforeEach
    void setUp() {
        CALLS.set(0);
        RESPONSE.set(new StubResponse(200, PARTIAL_BILL, 0));
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
    }

    @Test
    void acceptsOwnerAndStorekeeperAndKeepsRawFieldsSeparateFromInferredValues() throws Exception {
        var observedTenant = new AtomicReference<UUID>();
        doAnswer(invocation -> {
            observedTenant.set(TenantContextHolder.getTenantId());
            return invocation.callRealMethod();
        }).when(pipeline).extractBill(any(), isNull());
        for (String role : List.of("OWNER", "MANAGER", "STOREKEEPER")) {
            String tenant = role.equals("OWNER") ? TENANT_A : TENANT_B;
            var response = upload(token(role, tenant), SECRET, "file", png(), "?model=client-model");
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(observedTenant).hasValue(UUID.fromString(tenant));
            JsonNode body = JSON.readTree(response.body());
            JsonNode data = body.path("data");
            assertThat(body.path("success").asBoolean()).isTrue();
            assertThat(data.path("model").asString()).isEqualTo("test-server-model");
            assertThat(data.path("invoiceNumber").isNull()).isTrue();
            assertThat(data.path("lines").get(0).path("unitPrice").isNull()).isTrue();
            assertThat(data.path("lines").get(0).path("inferredUnitPrice").asInt()).isEqualTo(40000);
            assertThat(data.path("mathValid").asBoolean()).isFalse();
            assertThat(data.path("issues").valueStream().map(issue -> issue.path("code").asString()).toList())
                    .contains("MISSING_UNIT", "MISSING_FIELD", "TOTAL_MISMATCH");
            assertThat(data.has("rawModelContent")).isFalse();
        }
        assertThat(CALLS).hasValue(3);
    }

    @Test
    void deniesMissingOrInvalidJwtRoleSecretAndTenantBeforeGemini() throws Exception {
        byte[] image = png();
        assertThat(upload(null, SECRET, "file", image, "").statusCode()).isEqualTo(401);
        assertThat(upload("invalid", SECRET, "file", image, "").statusCode()).isEqualTo(401);
        assertThat(upload(token("CASHIER", TENANT_A), SECRET, "file", image, "").statusCode()).isEqualTo(403);
        assertThat(upload(token("OWNER", TENANT_A), "wrong", "file", image, "").statusCode()).isEqualTo(403);
        expectError(upload(token("OWNER", null), SECRET, "file", image, ""), 403, "TENANT_REQUIRED");
        expectError(upload(token("OWNER", "1-1-1-1-1"), SECRET, "file", image, ""), 403, "TENANT_REQUIRED");
        assertThat(CALLS).hasValue(0);
    }

    @Test
    void validatesFilesAndKeepsPocOutsideDefaultProfile() throws Exception {
        String bearer = token("OWNER", TENANT_A);
        expectError(upload(bearer, SECRET, "other", png(), ""), 400, "INVALID_IMAGE");
        expectError(upload(bearer, SECRET, "file", new byte[]{1, 2, 3}, ""), 400, "INVALID_IMAGE");
        expectError(upload(bearer, SECRET, "file", new byte[10 * 1024 * 1024 + 1], ""), 413, "IMAGE_TOO_LARGE");
        expectError(upload(bearer, SECRET, "file", png(5100, 5100), ""), 413, "IMAGE_TOO_LARGE");
        HttpRequest poc = request("/api/v1/ai/poc/gemini/health")
                .header("Authorization", "Bearer " + bearer)
                .GET()
                .build();
        assertThat(http.send(poc, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        assertThat(CALLS).hasValue(0);
    }

    @Test
    void returnsStableErrorsForMalformedUpstreamResponsesRateLimitAndTimeout() throws Exception {
        String bearer = token("OWNER", TENANT_A);
        byte[] image = png();
        RESPONSE.set(new StubResponse(200, "{\"lines\":[null]}", 0));
        expectError(upload(bearer, SECRET, "file", image, ""), 502, "OCR_UPSTREAM_ERROR");

        RESPONSE.set(new StubResponse(500, "upstream internal detail", 0));
        var upstreamFailure = upload(bearer, SECRET, "file", image, "");
        expectError(upstreamFailure, 502, "OCR_UPSTREAM_ERROR");
        assertThat(upstreamFailure.body()).doesNotContain("upstream internal detail");

        RESPONSE.set(new StubResponse(429, "upstream quota detail", 0));
        expectError(upload(bearer, SECRET, "file", image, ""), 429, "OCR_RATE_LIMITED");

        RESPONSE.set(new StubResponse(200, PARTIAL_BILL, 6_000));
        expectError(upload(bearer, SECRET, "file", image, ""), 504, "OCR_TIMEOUT");
    }

    @Test
    void acceptsOnlyAuthorizedAggregateReviewCounts() throws Exception {
        var observed = new AtomicReference<UUID>();
        doAnswer(invocation -> {
            observed.set(TenantContextHolder.getTenantId());
            return invocation.callRealMethod();
        }).when(policy).requireEnabled(any());
        assertThat(review("CASHIER", 4, 1).statusCode()).isEqualTo(403);
        expectError(review("OWNER", 4, 5), 400, "OCR_INVALID_REVIEW");
        observed.set(null);
        assertThat(review("STOREKEEPER", 4, 1).statusCode()).isEqualTo(200);
        assertThat(observed).hasValue(UUID.fromString(TENANT_A));
        assertThat(CALLS).hasValue(0);
    }

    private HttpResponse<String> review(String role, int reviewed, int corrected) throws Exception {
        String body = JSON.writeValueAsString(Map.of("reviewedFields", reviewed, "correctedFields", corrected));
        var request = request("/api/v1/ai/bill-ocr/review")
                .header("X-Tenant-Id", TENANT_B)
                .header("Authorization", "Bearer " + token(role, TENANT_A))
                .header("X-Internal-Secret", SECRET)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> upload(String token, String secret, String part, byte[] data, String query)
            throws IOException, InterruptedException {
        byte[] head = ("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"" + part
                + "\"; filename=\"bill.png\"\r\nContent-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] end = ("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8);
        var request = request("/api/v1/ai/bill-ocr" + query)
                .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .header("X-Internal-Secret", secret)
                .header("X-Tenant-Id", TENANT_B)
                .header("X-User-Role", "OWNER");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.POST(HttpRequest.BodyPublishers.ofByteArrays(List.of(head, data, end))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20));
    }

    private static void expectError(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(status);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.path("success").asBoolean()).isFalse();
        assertThat(body.path("errors").path("code").asString()).isEqualTo(code);
    }

    private static byte[] png() throws IOException {
        return png(12, 12);
    }

    private static byte[] png(int width, int height) throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY), "png", output);
        return output.toByteArray();
    }

    private static RSAKey signingKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("ocr-test").generate();
        } catch (JOSEException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String token(String role, String tenant) throws JOSEException {
        var claims = new JWTClaimsSet.Builder()
                .subject("tester")
                .expirationTime(Date.from(Instant.now().plusSeconds(120)))
                .claim("role", role)
                .claim("tenant_id", tenant);
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(JOSEObjectType.JWT)
                .keyID(SIGNING_KEY.getKeyID())
                .build(), claims.build());
        jwt.sign(new RSASSASigner(SIGNING_KEY));
        return jwt.serialize();
    }

    private static String upstreamUrl() {
        return "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
    }

    private static HttpServer startUpstream() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/jwks", exchange -> send(exchange, 200, new JWKSet(SIGNING_KEY.toPublicJWK())));
            server.createContext("/v1beta/models/test-server-model:generateContent", exchange -> {
                CALLS.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                StubResponse fixture = RESPONSE.get();
                try {
                    Thread.sleep(fixture.delayMs());
                    var parts = Map.of("parts", List.of(Map.of("text", fixture.body())));
                    Object body = fixture.status() == 200
                            ? Map.of("candidates", List.of(Map.of("content", parts)))
                            : Map.of("error", Map.of("message", fixture.body()));
                    send(exchange, fixture.status(), body);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    exchange.close();
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void send(HttpExchange exchange, int status, Object body) throws IOException {
        try (exchange) {
            Object payload = body instanceof JWKSet jwkSet ? jwkSet.toJSONObject() : body;
            byte[] bytes = JSON.writeValueAsBytes(payload);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private record StubResponse(int status, String body, long delayMs) {
    }

    @Test
    void rejectsUntrustedGatewayWrongRoleAndMissingBranchBeforeSalesLookup() throws Exception {
        String path = "/api/v1/ai/sales/questions";
        for (String role : List.of("OWNER", "MANAGER", "CASHIER")) {
            var request = request(path).header("Authorization", "Bearer " + token(role, TENANT_A))
                    .header("X-Internal-Secret", SECRET).GET().build();
            assertThat(http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        }
        var direct = request(path).header("Authorization", "Bearer " + token("OWNER", TENANT_A)).GET().build();
        assertThat(http.send(direct, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
    }
}
