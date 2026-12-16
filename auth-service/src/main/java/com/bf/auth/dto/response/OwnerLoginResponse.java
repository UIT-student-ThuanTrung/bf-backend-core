package com.bf.auth.dto.response;

import java.time.Instant;
import java.util.List;

public record OwnerLoginResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        UserSummaryResponse user,
        TenantSummaryResponse currentTenant,
        List<TenantSummaryResponse> availableTenants,
        String refreshToken,
        Instant refreshExpiresAt
) implements OwnerMfaResponses.LoginResult {
    public OwnerLoginResponse(
            String accessToken,
            String tokenType,
            long expiresIn,
            UserSummaryResponse user,
            TenantSummaryResponse currentTenant,
            List<TenantSummaryResponse> availableTenants
    ) {
        this(accessToken, tokenType, expiresIn, user, currentTenant, availableTenants, null, null);
    }

    public OwnerLoginResponse withRefresh(String refreshToken, Instant refreshExpiresAt) {
        return new OwnerLoginResponse(
                accessToken,
                tokenType,
                expiresIn,
                user,
                currentTenant,
                availableTenants,
                refreshToken,
                refreshExpiresAt
        );
    }
}
