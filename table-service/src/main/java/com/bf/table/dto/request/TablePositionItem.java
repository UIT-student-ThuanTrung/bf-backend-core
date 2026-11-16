package com.bf.table.dto.request;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record TablePositionItem(
        @NotNull(message = "Table ID must not be null")
        UUID tableId,

        @NotNull(message = "Position X must not be null")
        Integer posX,

        @NotNull(message = "Position Y must not be null")
        Integer posY
) {
}
