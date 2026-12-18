package com.bf.common.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record VietQrLookupRequest(
        @NotBlank @Pattern(regexp = "[PSUJ][A-Z0-9]{12}") String reference,
        @NotBlank @Size(max = 34) String bankAccount
) {}
