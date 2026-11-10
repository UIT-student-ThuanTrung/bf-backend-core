package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record SwitchTenantRequest(
        @NotNull(message = "Target tenantId is required")
        UUID tenantId
) {}
