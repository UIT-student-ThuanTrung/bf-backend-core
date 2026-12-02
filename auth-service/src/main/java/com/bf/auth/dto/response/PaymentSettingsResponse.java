package com.bf.auth.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentSettingsResponse(
        UUID branchId,
        boolean cashEnabled,
        boolean vietQrEnabled,
        boolean cardEnabled,
        boolean walletEnabled,
        BigDecimal vatRate,
        String bankBin,
        String accountNumber,
        String accountName,
        boolean webhookSecretConfigured,
        Instant vietQrVerifiedAt,
        Instant updatedAt
) {}
