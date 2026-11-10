package com.bf.auth.dto.response;

import java.util.UUID;

public record TenantSummaryResponse(
        UUID id,
        String tenantCode,
        String tenantName,
        String status
) {}
