package com.bf.inventory.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record SaleConsumptionReversalRequest(
        @NotNull UUID operationKey,
        @NotNull UUID sourcePartId,
        @NotBlank @Size(max = 500) String reason) {}
