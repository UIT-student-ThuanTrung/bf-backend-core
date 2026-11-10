package com.bf.auth.dto.response;

public record ValidateResetTokenResponse(
        boolean valid,
        String message
) {}
