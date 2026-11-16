package com.bf.table.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CreateTableRequest(
        @NotNull(message = "Area ID must not be null")
        UUID areaId,

        @NotBlank(message = "Table code must not be blank")
        @Size(max = 30, message = "Table code must not exceed 30 characters")
        String tableCode,

        @NotBlank(message = "Table name must not be blank")
        @Size(max = 100, message = "Table name must not exceed 100 characters")
        String tableName,

        @Min(value = 1, message = "Capacity must be at least 1")
        Integer capacity,

        Integer posX,

        Integer posY
) {
}
