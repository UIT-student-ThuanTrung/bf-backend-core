package com.bf.ai.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "ai.ocr")
public record OcrImageProperties(
        @Min(512) @Max(4096) int maxImageDimension,
        @DecimalMin("0.3") @DecimalMax("1.0") float jpegQuality
) {}
