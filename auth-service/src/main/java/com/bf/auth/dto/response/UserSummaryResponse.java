package com.bf.auth.dto.response;

import java.util.UUID;

public record UserSummaryResponse(
        UUID id,
        String email,
        String fullName,
        String roleCode,
        String status
) {}
