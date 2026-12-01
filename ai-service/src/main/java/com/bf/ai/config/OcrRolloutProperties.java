package com.bf.ai.config;

import jakarta.validation.constraints.Min;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("ai.ocr.rollout")
public record OcrRolloutProperties(
        boolean enabled,
        boolean allowAllTenants,
        Set<UUID> allowedTenants,
        @Min(0) int dailyTenantLimit
) {
    public OcrRolloutProperties {
        allowedTenants = allowedTenants == null ? Set.of() : Set.copyOf(allowedTenants);
    }
}
