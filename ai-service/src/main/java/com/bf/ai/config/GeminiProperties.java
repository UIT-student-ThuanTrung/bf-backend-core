package com.bf.ai.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "ai.gemini")
public record GeminiProperties(
        @NotBlank String baseUrl,
        String apiKey,
        @NotBlank String model,
        @DecimalMin("0.0") @DecimalMax("1.0") double temperature,
        @Min(-1) @Max(24576) int thinkingBudget,
        @Min(1) @Max(120) int connectTimeoutSeconds,
        @Min(5) @Max(300) int readTimeoutSeconds
) {
    public GeminiProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "https://generativelanguage.googleapis.com";
        }
        if (apiKey == null) {
            apiKey = "";
        }
        if (model == null || model.isBlank()) {
            model = "gemini-2.5-flash";
        }
        if (connectTimeoutSeconds <= 0) {
            connectTimeoutSeconds = 10;
        }
        if (readTimeoutSeconds <= 0) {
            readTimeoutSeconds = 60;
        }
    }

    public static GeminiProperties of(
            String baseUrl,
            String apiKey,
            String model,
            double temperature,
            int connectTimeoutSeconds,
            int readTimeoutSeconds
    ) {
        return new GeminiProperties(
                baseUrl, apiKey, model, temperature, 0, connectTimeoutSeconds, readTimeoutSeconds
        );
    }

    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank() && !"REPLACE_WITH_YOUR_GEMINI_API_KEY".equals(apiKey.strip());
    }
}
