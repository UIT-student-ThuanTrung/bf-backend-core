package com.bf.ai.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.ai.config.GeminiProperties;
import com.bf.ai.ocr.OcrModels.ProcessedImage;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class GeminiVisionBillOcrProviderTest {

    private HttpServer server;
    private GeminiVisionBillOcrProvider provider;
    private final JsonMapper jsonMapper = JsonMapper.builder().findAndAddModules().build();
    private final AtomicReference<String> capturedBody = new AtomicReference<>();
    private final AtomicReference<String> capturedApiKey = new AtomicReference<>();
    private final AtomicReference<String> capturedPath = new AtomicReference<>();
    private final AtomicInteger upstreamFailures = new AtomicInteger();
    private final AtomicInteger upstreamRequests = new AtomicInteger();
    private int upstreamFailureStatus = 503;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models/", exchange -> {
            capturedPath.set(exchange.getRequestURI().getPath());
            capturedApiKey.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (upstreamRequests.incrementAndGet() <= upstreamFailures.get()) {
                exchange.sendResponseHeaders(upstreamFailureStatus, -1);
                exchange.close();
                return;
            }

            String modelJson = """
                    {
                      "supplierName": "Quán Trà Sữa Phan Văn Trị",
                      "invoiceNumber": "HD010222-0134",
                      "invoiceDate": "2022-02-01",
                      "currency": "VND",
                      "subtotal": 167000,
                      "discount": 0,
                      "vatAmount": 167000,
                      "totalAmount": 334000,
                      "lines": [
                        {
                          "rawName": "Sữa tươi đường đen",
                          "purchaseUnit": "ly",
                          "quantity": 1,
                          "unitPrice": 28000,
                          "lineTotal": 28000,
                          "confidence": 0.99
                        }
                      ]
                    }
                    """;

            Map<String, Object> envelope = Map.of(
                    "candidates", List.of(
                            Map.of("content", Map.of("parts", List.of(Map.of("text", "```json\n" + modelJson + "```"))))
                    )
            );
            byte[] resp = jsonMapper.writeValueAsBytes(envelope);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();

        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        var props = GeminiProperties.of(baseUrl, "test-gemini-key", "gemini-2.5-flash", 0.0, 5, 30);
        provider = new GeminiVisionBillOcrProvider(
                RestClient.builder().baseUrl(baseUrl).build(), props, jsonMapper
        );
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsInlineImageToGeminiAndParsesStructuredJson() {
        var image = new ProcessedImage(
                "image/jpeg", "sha", 10, 10, 500, 600, 500, 600, false, new byte[]{1, 2, 3, 4}
        );

        var result = provider.extract(image, null);

        assertThat(result.pipelineMode()).isEqualTo(GeminiVisionBillOcrProvider.PIPELINE_MODE);
        assertThat(result.model()).isEqualTo("gemini-2.5-flash");
        assertThat(result.extraction().invoiceNumber()).isEqualTo("HD010222-0134");
        assertThat(result.extraction().totalAmount()).isEqualByComparingTo("334000");
        assertThat(result.extraction().lines()).hasSize(1);

        assertThat(capturedPath.get()).isEqualTo("/v1beta/models/gemini-2.5-flash:generateContent");
        assertThat(capturedApiKey.get()).isEqualTo("test-gemini-key");

        JsonNode sent = jsonMapper.readTree(capturedBody.get());
        assertThat(sent.path("systemInstruction").path("parts").get(0).path("text").asString())
                .contains("visibly tilted", "request a retake", "empty \"lines\" array");
        assertThat(sent.path("generationConfig").path("responseMimeType").asString()).isEqualTo("application/json");
        assertThat(sent.path("generationConfig").path("temperature").asDouble()).isEqualTo(0.0);
        assertThat(sent.path("generationConfig").path("thinkingConfig").path("thinkingBudget").asInt()).isEqualTo(0);
        assertThat(sent.path("contents").get(0).path("parts").get(1).path("inlineData").path("mimeType").asString())
                .isEqualTo("image/jpeg");
        assertThat(sent.path("contents").get(0).path("parts").get(1).path("inlineData").path("data").asString())
                .isNotBlank();
    }

    @Test
    void throwsClear503ErrorWhenApiKeyMissing() {
        var missingKeyProps = GeminiProperties.of(
                "http://127.0.0.1:1", "", "gemini-2.5-flash", 0.0, 5, 30
        );
        var unconfigured = new GeminiVisionBillOcrProvider(
                RestClient.builder().baseUrl("http://127.0.0.1:1").build(), missingKeyProps, jsonMapper
        );
        var image = new ProcessedImage(
                "image/jpeg", "sha", 10, 10, 500, 600, 500, 600, false, new byte[]{1, 2, 3, 4}
        );

        assertThatThrownBy(() -> unconfigured.extract(image, null))
                .isInstanceOf(OcrException.class)
                .hasMessageContaining("GEMINI_API_KEY");
        assertThat(unconfigured.checkGeminiHealth().apiKeyConfigured()).isFalse();
    }

    @Test
    void retriesAConnectionTimeoutOnceAndReturnsTheExtraction() {
        var attempts = new AtomicInteger();
        var delegate = new SimpleClientHttpRequestFactory();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        var client = RestClient.builder().baseUrl(baseUrl).requestFactory((uri, method) -> {
            if (attempts.incrementAndGet() == 1) {
                throw new HttpConnectTimeoutException("connection timeout");
            }
            return delegate.createRequest(uri, method);
        }).build();
        var properties = GeminiProperties.of(baseUrl, "test-gemini-key", "gemini-2.5-flash", 0.0, 5, 30);
        var retryingProvider = new GeminiVisionBillOcrProvider(client, properties, jsonMapper);
        var image = new ProcessedImage(
                "image/jpeg", "sha", 10, 10, 500, 600, 500, 600, false, new byte[]{1, 2, 3, 4}
        );

        assertThat(retryingProvider.extract(image, null).extraction().invoiceNumber()).isEqualTo("HD010222-0134");
        assertThat(attempts).hasValue(2);
    }

    @Test
    void capsConnectionRetriesAndDoesNotRetryResponseTimeouts() {
        assertTimeoutAttempts(new HttpConnectTimeoutException("connection timeout"), 2, "connecting");
        assertTimeoutAttempts(new HttpTimeoutException("response timeout"), 1, "response");
    }

    @Test
    void retriesAnOverloadedProviderAndReturnsTheExtraction() {
        upstreamFailures.set(1);
        var image = new ProcessedImage(
                "image/jpeg", "sha", 10, 10, 500, 600, 500, 600, false, new byte[]{1, 2, 3, 4}
        );

        assertThat(provider.extract(image, null).extraction().invoiceNumber()).isEqualTo("HD010222-0134");
        assertThat(upstreamRequests).hasValue(2);
    }

    @Test
    void returns503AfterTheOnlyOverloadRetryFails() {
        upstreamFailures.set(2);
        assertUpstreamFailure(503, 2);
    }

    @Test
    void doesNotRetryProviderRateLimits() {
        upstreamFailureStatus = 429;
        upstreamFailures.set(1);
        assertUpstreamFailure(429, 1);
    }

    private void assertUpstreamFailure(int expectedStatus, int expectedAttempts) {
        var image = new ProcessedImage(
                "image/jpeg", "sha", 10, 10, 500, 600, 500, 600, false, new byte[]{1, 2, 3, 4}
        );

        assertThatThrownBy(() -> provider.extract(image, null))
                .isInstanceOfSatisfying(OcrException.class,
                        exception -> assertThat(exception.status()).isEqualTo(expectedStatus));
        assertThat(upstreamRequests).hasValue(expectedAttempts);
    }

    private void assertTimeoutAttempts(IOException failure, int expectedAttempts, String message) {
        var attempts = new AtomicInteger();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        var client = RestClient.builder().baseUrl(baseUrl).requestFactory((uri, method) -> {
            attempts.incrementAndGet();
            throw failure;
        }).build();
        var properties = GeminiProperties.of(baseUrl, "test-gemini-key", "gemini-2.5-flash", 0.0, 5, 30);
        var retryingProvider = new GeminiVisionBillOcrProvider(client, properties, jsonMapper);
        var image = new ProcessedImage(
                "image/jpeg", "sha", 10, 10, 500, 600, 500, 600, false, new byte[]{1, 2, 3, 4}
        );

        assertThatThrownBy(() -> retryingProvider.extract(image, null))
                .isInstanceOfSatisfying(OcrException.class, exception -> assertThat(exception.status()).isEqualTo(504))
                .hasMessageContaining(message);
        assertThat(attempts).hasValue(expectedAttempts);
    }
}
