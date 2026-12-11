package com.bf.order.dto.response;

import java.time.Instant;
import java.util.UUID;

public record VietQrSessionResponse(
        UUID orderId, String reference, long amount, String status, Instant expiresAt, String qrCode
) {}
