package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotBlank;

public record PlatformLoginRequest(
        @NotBlank(message = "Username or email is required")
        String usernameOrEmail,

        @NotBlank(message = "Password is required")
        String password
) {
    @Override public String toString() { return "PlatformLoginRequest[REDACTED]"; }
}

