package com.bf.order.domain;

import java.time.Instant;
import java.util.UUID;

public record OrderLookup(UUID orderId, String status, Instant createdAt, String queueNo,
                              String reference, String reviewStatus, Long amount) {}
