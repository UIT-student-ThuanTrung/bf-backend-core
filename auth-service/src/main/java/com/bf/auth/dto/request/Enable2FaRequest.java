package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record Enable2FaRequest(
        @NotBlank(message = "Pre-auth temp token is required")
        String tempToken,

        @NotBlank(message = "2FA verification code is required")
        @Pattern(regexp = "^\\d{6}$", message = "2FA code must be exactly 6 digits")
        String code
) {
    @Override public String toString() { return "Enable2FaRequest[REDACTED]"; }
}

