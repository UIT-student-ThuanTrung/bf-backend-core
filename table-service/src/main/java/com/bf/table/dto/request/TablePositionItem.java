package com.bf.table.dto.request;

import com.bf.table.entity.enums.TableShape;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record TablePositionItem(
        @NotNull(message = "Table ID must not be null")
        UUID tableId,

        @NotNull(message = "Position X must not be null")
        Integer posX,

        @NotNull(message = "Position Y must not be null")
        Integer posY,

        @Min(value = 1, message = "Capacity must be at least 1")
        Integer capacity,

        TableShape shape,

        Integer rotation
) {

    public TablePositionItem(UUID tableId, Integer posX, Integer posY) {
        this(tableId, posX, posY, null, null, null);
    }
}
