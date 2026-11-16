package com.bf.table.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

public record UpdateTablePositionsRequest(
        @NotEmpty(message = "Table positions list must not be empty")
        List<@Valid TablePositionItem> positions
) {
}
