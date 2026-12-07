package com.bf.auth.dto.response;

import java.time.Instant;

public record VietQrVerificationResponse(String reference, long amount, String qrCode, Instant expiresAt) {}
