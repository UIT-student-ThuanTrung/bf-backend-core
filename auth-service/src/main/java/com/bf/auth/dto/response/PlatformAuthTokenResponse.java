package com.bf.auth.dto.response;

public record PlatformAuthTokenResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        AdminProfileResponse profile
) {
    @Override public String toString() { return "PlatformAuthTokenResponse[REDACTED]"; }
}

