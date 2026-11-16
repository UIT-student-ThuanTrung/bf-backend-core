package com.bf.table.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateAreaRequest(
        @NotBlank(message = "Area name must not be blank")
        @Size(max = 100, message = "Area name must not exceed 100 characters")
        String areaName,

        Integer sortOrder,

        Boolean isActive
) {
}
