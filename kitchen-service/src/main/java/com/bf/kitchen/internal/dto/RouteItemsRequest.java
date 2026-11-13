package com.bf.kitchen.internal.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

public record RouteItemsRequest(
        @NotEmpty(message = "Items list must not be empty")
        List<@Valid RouteItemDto> items
) {
}
