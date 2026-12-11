package com.bf.order.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RefundOrderRequest(@NotBlank @Size(max = 500) String reason) {}
