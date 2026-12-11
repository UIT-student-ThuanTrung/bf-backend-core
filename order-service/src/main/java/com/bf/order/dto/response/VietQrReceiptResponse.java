package com.bf.order.dto.response;

import java.time.Instant;

public record VietQrReceiptResponse(String transactionId, long amount, Instant occurredAt, String status) {}
