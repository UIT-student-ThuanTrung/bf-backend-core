package com.bf.order.dto.request;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RefundOrderRequest(
        @NotBlank @Size(max = 500) String reason,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(maxLength = 128, description = "Completed external refund transfer reference, required for a single VietQR payment")
        String manualQrRefundReference) {}
