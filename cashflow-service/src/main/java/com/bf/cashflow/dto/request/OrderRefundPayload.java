package com.bf.cashflow.dto.request;

import com.fasterxml.jackson.annotation.JsonInclude;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderRefundPayload(
        @NotNull UUID eventId,
        @NotNull UUID tenantId,
        @NotNull UUID branchId,
        @NotNull UUID shiftId,
        @NotNull UUID orderId,
        @NotNull UUID refundId,
        @NotNull @Pattern(regexp = "CASH|VIETQR|CARD|OTHER") String paymentMethod,
        @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 0)
                BigDecimal amount,
        String reason,
        Instant occurredAt,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Size(max = 128) String manualQrRefundReference) {}
