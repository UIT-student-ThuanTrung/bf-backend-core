package com.bf.auth.dto.response;

import java.util.UUID;

public record AdminProfileResponse(
        UUID id,
        String username,
        String email,
        String fullName,
        String role
) {}

