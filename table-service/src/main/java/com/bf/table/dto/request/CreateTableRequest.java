package com.bf.table.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CreateTableRequest(
        @NotNull(message = "Khu vực không được để trống")
        UUID areaId,

        @NotBlank(message = "Mã bàn không được để trống")
        @Size(max = 30, message = "Mã bàn tối đa 30 ký tự")
        String tableCode,

        @NotBlank(message = "Tên bàn không được để trống")
        @Size(max = 100, message = "Tên bàn tối đa 100 ký tự")
        String tableName,

        @Min(value = 1, message = "Sức chứa tối thiểu 1 người")
        Integer capacity,

        Integer posX,

        Integer posY
) {
}
