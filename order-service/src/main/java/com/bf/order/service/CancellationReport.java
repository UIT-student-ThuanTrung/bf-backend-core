package com.bf.order.service;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.SentItemChange.Reason;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.security.OrderScope;

import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class CancellationReport {
    private final OrderTransactionExecutor transactions;

    public CancellationReport(OrderTransactionExecutor transactions) {
        this.transactions = transactions;
    }

    public record CancelledLine(
            UUID eventId,
            Instant occurredAt,
            UUID actorId,
            UUID orderId,
            UUID itemId,
            Reason reason,
            boolean kitchenAcknowledged) {}

    public record CancellationPage(
            UUID tenantId,
            UUID branchId,
            Instant fromInclusive,
            Instant toExclusive,
            List<CancelledLine> entries,
            boolean hasMore) {}

    // A committed order cancellation is distinct from the kitchen acknowledging its delivery.
    // Never expose the original payload or free-form legacy reasons.
    private static final String SOURCE =
            """
            WITH changes AS (
              SELECT event_id, created_at, actor_id, order_id, acknowledged_at,
                     CASE WHEN jsonb_typeof(payload->'orderItemId')='string'
                          AND payload->>'orderItemId' ~* '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$'
                          THEN (payload->>'orderItemId')::uuid END AS item_id,
                     CASE WHEN payload->>'reason' IN
                          ('CUSTOMER_CHANGED_MIND','INPUT_ERROR','OUT_OF_STOCK','PREPARATION_ERROR','OTHER')
                          THEN payload->>'reason' END AS reason
              FROM order_outbox
              WHERE tenant_id=? AND branch_id=? AND target='KITCHEN'
                AND (payload->>'action'='ITEM_CANCELLED'
                     OR (payload->>'action'='CANCEL_REQUESTED' AND acknowledged_at IS NOT NULL))
                AND created_at>=? AND created_at<?
            )
            SELECT * FROM changes WHERE TRUE
            """;

    public CancellationPage list(UUID actor, Reason reason, Instant from, Instant to, int page) {
        var owner = OrderScopeContext.require();
        if (owner.role() != OrderScope.Role.OWNER) {
            throw new OrderFailure(403, "OWNER_REQUIRED");
        }
        if (page < 0 || (from != null && to != null && !from.isBefore(to))) {
            throw new OrderFailure(400, "INVALID_CANCELLATION_FILTER");
        }
        return transactions.read(
                sql -> {
                    var now = sql.queryForObject("SELECT now()", Timestamp.class).toInstant();
                    var floor = now.atZone(ZoneOffset.UTC).minusMonths(12).toInstant();
                    var start = from == null || from.isBefore(floor) ? floor : from;
                    var end = to == null || to.isAfter(now) ? now : to;
                    var query = new StringBuilder(SOURCE);
                    var args =
                            new ArrayList<Object>(
                                    List.of(
                                            owner.tenantId(),
                                            owner.branchId(),
                                            Timestamp.from(start),
                                            Timestamp.from(end)));
                    if (actor != null) {
                        query.append(" AND actor_id=?");
                        args.add(actor);
                    }
                    if (reason != null) {
                        query.append(" AND reason=?");
                        args.add(reason.name());
                    }
                    query.append(" ORDER BY created_at DESC,event_id DESC LIMIT 51 OFFSET ?");
                    args.add(50L * page);
                    var rows =
                            sql.query(
                                    query.toString(),
                                    (row, n) ->
                                            new CancelledLine(
                                                    row.getObject("event_id", UUID.class),
                                                    row.getTimestamp("created_at").toInstant(),
                                                    row.getObject("actor_id", UUID.class),
                                                    row.getObject("order_id", UUID.class),
                                                    row.getObject("item_id", UUID.class),
                                                    row.getString("reason") == null
                                                            ? null : Reason.valueOf(row.getString("reason")),
                                                    row.getTimestamp("acknowledged_at") != null),
                                    args.toArray());
                    return new CancellationPage(
                            owner.tenantId(), owner.branchId(), start, end, rows.stream().limit(50).toList(), rows.size() > 50);
                });
    }
}
