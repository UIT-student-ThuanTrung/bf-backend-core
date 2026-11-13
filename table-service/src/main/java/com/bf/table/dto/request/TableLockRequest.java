package com.bf.table.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TableLockRequest(
        @NotBlank(message = "Staff or device identifier (lockedBy) must not be blank")
        @Size(max = 100, message = "lockedBy must not exceed 100 characters")
        String lockedBy
) {
}
