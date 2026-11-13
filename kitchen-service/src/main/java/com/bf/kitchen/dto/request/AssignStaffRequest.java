package com.bf.kitchen.dto.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public record AssignStaffRequest(
        @NotNull(message = "User ID must not be null")
        UUID userId,

        @NotEmpty(message = "Prep area IDs list must not be empty")
        List<UUID> prepAreaIds
) {
}
