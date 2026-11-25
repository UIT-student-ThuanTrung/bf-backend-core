package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotBlank;

public record Setup2FaRequest(
        @NotBlank(message = "Pre-auth temp token is required")
        String tempToken
) {
    @Override public String toString() { return "Setup2FaRequest[REDACTED]"; }
}

