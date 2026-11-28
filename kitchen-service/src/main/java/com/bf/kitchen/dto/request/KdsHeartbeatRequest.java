package com.bf.kitchen.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record KdsHeartbeatRequest(
        @NotBlank(message = "deviceId is required")
        @Size(max = 100, message = "deviceId must not exceed 100 characters")
        String deviceId,

        @Size(max = 30)
        String status
) {}
