package com.bf.order.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record VietQrReconcileRequest(@NotBlank @Size(max = 255) String reason) {}
