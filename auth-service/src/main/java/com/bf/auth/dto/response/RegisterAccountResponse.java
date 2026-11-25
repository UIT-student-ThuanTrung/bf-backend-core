package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.UserStatus;

import java.time.Instant;
import java.util.UUID;

public record RegisterAccountResponse(
    UUID userId,
    String fullName,
    String phone,
    String email,
    UserStatus status,
    Instant createdAt,
    String registrationProof,
    Instant registrationProofExpiresAt
) {
    public RegisterAccountResponse(UUID userId, String fullName, String phone, String email,
                                   UserStatus status, Instant createdAt) {
        this(userId, fullName, phone, email, status, createdAt, null, null);
    }

    @Override public String toString() { return "RegisterAccountResponse[REDACTED]"; }
}
