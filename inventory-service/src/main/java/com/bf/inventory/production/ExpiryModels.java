package com.bf.inventory.production;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ExpiryModels {
    private ExpiryModels() {}

    public record Proposal(@NotNull UUID requestId, @NotNull UUID lotId,
                           @NotNull @Positive @Digits(integer = 9, fraction = 3) BigDecimal quantity,
                           @NotBlank @Size(max = 250) String reason) {}

    public record Decision(@NotNull Boolean approve) {}

    public record Entry(UUID lotId, UUID ingredientId, String lotCode, String name, String unit, String kind,
                        Instant receivedAt, Instant expiresAt, BigDecimal remaining, boolean expired) {}

    public record Request(UUID requestId, UUID lotId, String lotCode, String name, String unit,
                          BigDecimal quantity, String reason, String status, Instant requestedAt,
                          Instant decidedAt, UUID documentId) {}

    public record Overview(UUID tenantId, UUID branchId, List<Entry> lots, List<Request> requests) {}
}
