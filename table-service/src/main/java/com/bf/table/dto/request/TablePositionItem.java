package com.bf.table.dto.request;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record TablePositionItem(
        @NotNull(message = "Mã bàn không được để trống")
        UUID tableId,

        @NotNull(message = "Tọa độ X không được để trống")
        Integer posX,

        @NotNull(message = "Tọa độ Y không được để trống")
        Integer posY
) {
}
