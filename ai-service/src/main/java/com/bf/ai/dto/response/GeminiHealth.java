package com.bf.ai.dto.response;

public record GeminiHealth(
        boolean apiKeyConfigured,
        String baseUrl,
        String model,
        String error
) {}
