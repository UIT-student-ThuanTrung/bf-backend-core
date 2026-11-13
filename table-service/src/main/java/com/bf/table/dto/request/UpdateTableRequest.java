package com.bf.table.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record UpdateTableRequest(
        UUID areaId,

        @NotBlank(message = "Tên bàn không được để trống")
        @Size(max = 100, message = "Tên bàn tối đa 100 ký tự")
        String tableName,

        @Min(value = 1, message = "Sức chứa tối thiểu 1 người")
        Integer capacity,

        Integer posX,

        Integer posY,

        Boolean isActive
) {
}
