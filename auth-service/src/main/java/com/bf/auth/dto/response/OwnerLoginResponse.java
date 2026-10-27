package com.bf.auth.dto.response;

import java.util.List;

public record OwnerLoginResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        UserSummaryResponse user,
        TenantSummaryResponse currentTenant,
        List<TenantSummaryResponse> availableTenants
) {}
