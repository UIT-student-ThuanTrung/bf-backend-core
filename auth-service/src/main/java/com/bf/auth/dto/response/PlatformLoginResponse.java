package com.bf.auth.dto.response;

public record PlatformLoginResponse(
        boolean mfaRequired,
        boolean setupRequired,
        String tempToken,
        String message
) {
    @Override public String toString() { return "PlatformLoginResponse[REDACTED]"; }
}

