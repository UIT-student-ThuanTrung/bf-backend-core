package com.bf.auth.dto.response;

public record SwitchTenantResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        TenantSummaryResponse currentTenant
) {}
