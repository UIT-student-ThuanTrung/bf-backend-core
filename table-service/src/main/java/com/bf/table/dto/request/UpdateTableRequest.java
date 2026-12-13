package com.bf.table.dto.request;

import com.bf.table.entity.enums.TableShape;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record UpdateTableRequest(
        UUID areaId,

        @NotBlank(message = "Table name must not be blank")
        @Size(max = 100, message = "Table name must not exceed 100 characters")
        String tableName,

        @Min(value = 1, message = "Capacity must be at least 1")
        Integer capacity,

        Integer posX,

        Integer posY,

        Boolean isActive,

        TableShape shape,

        Integer rotation
) {

    public UpdateTableRequest(
            UUID areaId,
            String tableName,
            Integer capacity,
            Integer posX,
            Integer posY,
            Boolean isActive
    ) {
        this(areaId, tableName, capacity, posX, posY, isActive, null, null);
    }
}
