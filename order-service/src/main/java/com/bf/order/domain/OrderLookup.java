package com.bf.order.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record OrderLookup(UUID orderId, String status, Instant createdAt, String queueNo,
                          String reference, String reviewStatus, Long amount,
                          UUID createdBy, UUID tableId, String orderType, BigDecimal itemTotal,
                          List<RefundEntry> refunds, List<CancelEntry> cancellations, DraftDiscard draftDiscard) {
    public OrderLookup(UUID orderId, String status, Instant createdAt, String queueNo,
                       String reference, String reviewStatus, Long amount) {
        this(orderId, status, createdAt, queueNo, reference, reviewStatus, amount, null, null, null, null, null, null, null);
    }

    public record DraftDiscard(Instant occurredAt, UUID actorId, String reason) {}

    public record RefundEntry(Instant refundedAt, UUID refundedBy, BigDecimal amount, String reason,
                              String paymentMethod) {}

    public record CancelEntry(Instant occurredAt, UUID actorId, String orderItemId, String reason) {}

    public record Filters(LocalDate from, LocalDate to, Order.Status status, Order.Type orderType,
                          UUID tableId, UUID createdBy, UUID paidBy, String method) {}
}
