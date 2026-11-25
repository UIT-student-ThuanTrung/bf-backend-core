package com.bf.auth.dto.response;

public record Setup2FaResponse(
        String secret,
        String qrCodeUri
) {
    @Override public String toString() { return "Setup2FaResponse[REDACTED]"; }
}

