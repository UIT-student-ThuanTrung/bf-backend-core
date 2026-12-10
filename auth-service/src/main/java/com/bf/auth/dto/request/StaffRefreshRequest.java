package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record StaffRefreshRequest(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String refreshToken) {}
