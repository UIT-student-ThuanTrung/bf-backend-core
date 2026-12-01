package com.bf.ai.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record BillOcrReviewRequest(
        @NotNull @PositiveOrZero @Max(1600) Integer reviewedFields,
        @NotNull @PositiveOrZero @Max(1600) Integer correctedFields
) {
}
