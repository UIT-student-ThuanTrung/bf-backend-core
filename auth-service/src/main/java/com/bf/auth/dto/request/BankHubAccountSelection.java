package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record BankHubAccountSelection(@NotNull UUID accountId) {
}
