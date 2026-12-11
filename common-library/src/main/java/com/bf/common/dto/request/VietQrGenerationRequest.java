package com.bf.common.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

public record VietQrGenerationRequest(
        @NotNull @Pattern(regexp = "[PV][A-Z0-9]{12}") String reference,
        @Positive long amount
) {}
