package com.bf.auth.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record UpdatePaymentSettingsRequest(
        @NotNull
        Boolean cashEnabled,
        @NotNull
        Boolean vietQrEnabled,
        @NotNull
        Boolean cardEnabled,
        @NotNull
        Boolean walletEnabled,
        @NotNull
        @DecimalMin("0")
        @DecimalMax("100")
        @Digits(integer = 3, fraction = 2)
        BigDecimal vatRate,
        @Pattern(regexp = "[0-9]{6}")
        String bankBin,
        @Pattern(regexp = "[A-Za-z0-9]{1,34}")
        String accountNumber,
        @Size(max = 120)
        String accountName,
        @Schema(accessMode = Schema.AccessMode.WRITE_ONLY)
        @Size(min = 1, max = 512)
        String webhookSecret
) {
    @Override
    public String toString() {
        return "UpdatePaymentSettingsRequest[redacted]";
    }
}
