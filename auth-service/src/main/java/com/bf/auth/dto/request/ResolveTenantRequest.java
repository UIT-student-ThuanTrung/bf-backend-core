package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ResolveTenantRequest(
    @NotBlank(message = "Tenant code must not be blank")
    @Size(min = 3, max = 50, message = "Tenant code must be between 3 and 50 characters")
    @Pattern(
        regexp = "^[a-zA-Z0-9\\-]+$",
        message = "Tenant code must only contain letters, numbers, and hyphens"
    )
    String tenantCode
) {}
