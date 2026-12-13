package com.bf.ai.ocr;

import com.bf.ai.config.GeminiProperties;
import com.bf.ai.dto.response.GeminiHealth;
import com.bf.ai.ocr.OcrModels.ProcessedImage;
import com.bf.ai.ocr.OcrModels.ProviderRawResult;
import com.bf.ai.ocr.OcrModels.RawBillExtraction;
import com.bf.common.multitenancy.TenantContextHolder;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@Slf4j
public class GeminiVisionBillOcrProvider {
    public static final String PIPELINE_MODE = "GEMINI_VISION";

    private static final long OVERLOAD_RETRY_DELAY_MS = 750;

    private final RestClient geminiRestClient;
    private final GeminiProperties properties;
    private final JsonMapper jsonMapper;

    public GeminiVisionBillOcrProvider(
            @Qualifier("geminiRestClient") RestClient geminiRestClient,
            GeminiProperties properties,
            JsonMapper jsonMapper
    ) {
        this.geminiRestClient = geminiRestClient;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
    }

    public ProviderRawResult extract(ProcessedImage image, String modelOverride) {
        if (!properties.hasApiKey()) {
            throw new OcrException(503,
                    "GEMINI_API_KEY is not configured. Set env GEMINI_API_KEY or put it in "
                            + "ai-service/src/main/resources/application-local.yml");
        }

        String model = (modelOverride == null || modelOverride.isBlank())
                ? properties.model()
                : modelOverride.trim();

        String base64Image = Base64.getEncoder().encodeToString(image.processedContent());
        Map<String, Object> payload = buildGenerateContentRequest(image.contentType(), base64Image);

        long startNanos = System.nanoTime();
        HttpResult http = generateWithRetry(model, payload);
        long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        if (http.statusCode() < 200 || http.statusCode() >= 300) {
            String apiError = extractGeminiError(http.body());
            int status = switch (http.statusCode()) {
                case 429, 503 -> http.statusCode();
                default -> 502;
            };
            throw new OcrException(status,
                    "Gemini API returned HTTP " + http.statusCode()
                            + " for model '" + model + "': " + apiError);
        }

        String rawContent = extractCandidateText(http.body(), model);
        String cleanedJson = stripMarkdownFences(rawContent);

        RawBillExtraction extraction;
        try {
            JsonNode document = jsonMapper.readTree(cleanedJson);
            JsonNode lines = document.path("lines");
            if (!document.isObject() || !lines.isArray()) {
                throw new OcrException(422, "Gemini output must contain a line items array");
            }
            for (JsonNode line : lines) {
                if (!line.isObject()) {
                    throw new OcrException(422, "Gemini line items must be JSON objects");
                }
            }
            extraction = jsonMapper.treeToValue(document, RawBillExtraction.class);
        } catch (JacksonException e) {
            throw new OcrException(422,
                    "Gemini output could not be parsed into RawBillExtraction JSON: " + e.getOriginalMessage(),
                    e);
        }

        return new ProviderRawResult(
                model,
                PIPELINE_MODE,
                latencyMs,
                rawContent,
                extraction
        );
    }

    private HttpResult generateWithRetry(String model, Map<String, Object> payload) {
        try {
            HttpResult result = generate(model, payload);
            if (result.statusCode() != 503) {
                return result;
            }
            log.warn("Gemini returned HTTP 503. Retrying once after a short delay.");
            waitBeforeOverloadRetry();
        } catch (RestClientException first) {
            if (!first.contains(HttpConnectTimeoutException.class)) {
                throw classifyTransportFailure(first);
            }
            log.warn("Gemini connection timed out before the request was sent. Retrying once.");
        }
        try {
            return generate(model, payload);
        } catch (RestClientException second) {
            throw classifyTransportFailure(second);
        }
    }

    private void waitBeforeOverloadRetry() {
        try {
            TimeUnit.MILLISECONDS.sleep(OVERLOAD_RETRY_DELAY_MS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new OcrException(503, "OCR retry was interrupted", interrupted);
        }
    }

    private HttpResult generate(String model, Map<String, Object> payload) {
        return geminiRestClient.post()
                .uri("/v1beta/models/{model}:generateContent", model)
                .header("x-goog-api-key", properties.apiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.ALL)
                .body(payload)
                .exchange((request, response) -> read(response));
    }

    private OcrException classifyTransportFailure(RestClientException failure) {
        if (failure.contains(HttpConnectTimeoutException.class)) {
            log.warn("Gemini connection timed out after retry.");
            return new OcrException(504, "Timed out connecting to the OCR provider", failure);
        }
        if (failure.contains(HttpTimeoutException.class) || failure.contains(SocketTimeoutException.class)) {
            log.warn("Gemini response timed out.");
            return new OcrException(504, "Timed out waiting for the OCR provider response", failure);
        }
        return new OcrException(503, "Could not reach the OCR provider", failure);
    }

    public GeminiHealth checkGeminiHealth() {
        if (!properties.hasApiKey()) {
            return new GeminiHealth(
                    false,
                    properties.baseUrl(),
                    properties.model(),
                    "GEMINI_API_KEY is missing"
            );
        }
        return new GeminiHealth(true, properties.baseUrl(), properties.model(), null);
    }

    Map<String, Object> buildGenerateContentRequest(String mimeType, String base64Image) {
        Map<String, Object> systemInstruction = Map.of(
                "parts", List.of(Map.of("text", BillOcrPrompt.SYSTEM_PROMPT))
        );

        Map<String, Object> inlineData = Map.of(
                "mimeType", mimeType,
                "data", base64Image
        );
        Map<String, Object> userContent = Map.of(
                "role", "user",
                "parts", List.of(
                        Map.of("text", BillOcrPrompt.USER_PROMPT),
                        Map.of("inlineData", inlineData)
                )
        );

        Map<String, Object> generationConfig = new LinkedHashMap<>();
        generationConfig.put("temperature", properties.temperature());
        generationConfig.put("responseMimeType", "application/json");
        if (properties.thinkingBudget() >= 0) {
            generationConfig.put("thinkingConfig", Map.of("thinkingBudget", properties.thinkingBudget()));
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("systemInstruction", systemInstruction);
        payload.put("contents", List.of(userContent));
        payload.put("generationConfig", generationConfig);
        return payload;
    }

    private String extractCandidateText(String responseBody, String model) {
        try {
            JsonNode root = jsonMapper.readTree(responseBody);
            logTokenUsage(root.path("usageMetadata"), model);
            JsonNode candidates = root.path("candidates");
            if (!candidates.isArray() || candidates.isEmpty()) {
                throw new OcrException(502, "Gemini response returned no candidates");
            }
            JsonNode parts = candidates.get(0).path("content").path("parts");
            if (!parts.isArray() || parts.isEmpty()) {
                throw new OcrException(502, "Gemini candidate returned no parts");
            }
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : parts) {
                JsonNode textNode = part.path("text");
                if (!textNode.isMissingNode() && !textNode.isNull()) {
                    sb.append(textNode.asString());
                }
            }
            String text = sb.toString().trim();
            if (text.isEmpty()) {
                throw new OcrException(502, "Gemini response text part was empty");
            }
            return text;
        } catch (JacksonException e) {
            throw new OcrException(502, "Invalid JSON envelope from Gemini API", e);
        }
    }

    private void logTokenUsage(JsonNode usage, String model) {
        var tenantId = TenantContextHolder.getTenantId();
        if (tenantId != null && usage.isObject()) {
            log.info("event=bill_ocr_usage tenant={} model={} input_tokens={} output_tokens={} thinking_tokens={}",
                    tenantId, model, usage.path("promptTokenCount").asInt(0),
                    usage.path("candidatesTokenCount").asInt(0), usage.path("thoughtsTokenCount").asInt(0));
        }
    }

    private String extractGeminiError(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return "(empty body)";
        }
        try {
            JsonNode root = jsonMapper.readTree(responseBody);
            String msg = root.path("error").path("message").asString("");
            if (!msg.isBlank()) {
                return msg;
            }
        } catch (JacksonException ignored) {
            // Fall back to raw snippet
        }
        String trimmed = responseBody.trim();
        return trimmed.length() <= 500 ? trimmed : trimmed.substring(0, 500) + "...";
    }

    private record HttpResult(int statusCode, String body) {}

    private static String stripMarkdownFences(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline > 0) {
                trimmed = trimmed.substring(firstNewline + 1);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3);
            }
        }
        return trimmed.trim();
    }

    private static HttpResult read(ClientHttpResponse res) throws IOException {
        int status = res.getStatusCode().value();
        byte[] bytes = res.getBody().readAllBytes();
        return new HttpResult(status, new String(bytes, StandardCharsets.UTF_8));
    }
}
