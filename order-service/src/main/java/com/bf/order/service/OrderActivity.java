package com.bf.order.service;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.security.OrderScope;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class OrderActivity {
    private final OrderTransactionExecutor transactions;

    public OrderActivity(OrderTransactionExecutor transactions) {
        this.transactions = transactions;
    }

    public enum Action { REFUND, REFUND_APPROVAL, DISCOUNT_APPROVAL, ITEM_APPROVAL }

    public record PosActivityEntry(
            String eventKey, Instant occurredAt, UUID actorId, Action action, UUID resourceId,
            UUID detailId, UUID deviceId, UUID requesterId, BigDecimal amount) {}

    public record PosActivityPage(
            UUID tenantId, UUID branchId, Instant fromInclusive, Instant toExclusive,
            List<PosActivityEntry> entries, boolean hasMore) {}

    private static final String SOURCE = """
            WITH events AS (
                SELECT tenant_id, branch_id, refund_id id, refunded_at occurred, refunded_by actor,
                       'REFUND' action, order_id, NULL::uuid item_id, NULL::uuid device_id,
                       NULL::uuid requester_id, amount FROM order_refunds
                UNION ALL
                SELECT tenant_id, branch_id, approval_id, approved_at, approver_id, 'REFUND_APPROVAL',
                       order_id, NULL, device_id, requester_id, NULL FROM order_refund_approval_uses
                UNION ALL
                SELECT tenant_id, branch_id, approval_id, approved_at, approver_id, 'DISCOUNT_APPROVAL',
                       order_id, NULL, device_id, requester_id, NULL FROM order_discount_approval_uses
                UNION ALL
                SELECT tenant_id, branch_id, approval_id, approved_at, approver_id, 'ITEM_APPROVAL',
                       order_id, item_id, device_id, requester_id, NULL FROM order_item_approvals
            )
            SELECT * FROM events WHERE tenant_id=? AND branch_id=? AND occurred>=? AND occurred<?
            """;

    public PosActivityPage list(UUID actor, Action action, Instant from, Instant to, int page) {
        var owner = OrderScopeContext.require();
        if (owner.role() != OrderScope.Role.OWNER) {
            throw new OrderFailure(403, "OWNER_REQUIRED");
        }
        if (page < 0 || (from != null && to != null && !from.isBefore(to))) {
            throw new OrderFailure(400, "INVALID_ACTIVITY_FILTER");
        }
        return transactions.read(sql -> {
            var now = sql.queryForObject("SELECT now()", Timestamp.class).toInstant();
            var floor = now.atZone(ZoneOffset.UTC).minusMonths(12).toInstant();
            var start = from == null || from.isBefore(floor) ? floor : from;
            var end = to == null || to.isAfter(now) ? now : to;
            var query = new StringBuilder(SOURCE);
            var args = new ArrayList<Object>(List.of(
                    owner.tenantId(), owner.branchId(), Timestamp.from(start), Timestamp.from(end)));
            if (actor != null) {
                query.append(" AND actor=?");
                args.add(actor);
            }
            if (action != null) {
                query.append(" AND action=?");
                args.add(action.name());
            }
            query.append(" ORDER BY occurred DESC, action, id DESC LIMIT 51 OFFSET ?");
            args.add(page * 50L);
            var rows = sql.query(query.toString(), (row, index) -> new PosActivityEntry(
                    row.getString("action") + "-" + row.getObject("id", UUID.class),
                    row.getTimestamp("occurred").toInstant(), row.getObject("actor", UUID.class),
                    Action.valueOf(row.getString("action")), row.getObject("order_id", UUID.class),
                    row.getObject("item_id", UUID.class), row.getObject("device_id", UUID.class),
                    row.getObject("requester_id", UUID.class), row.getBigDecimal("amount")), args.toArray());
            return new PosActivityPage(owner.tenantId(), owner.branchId(), start, end,
                    rows.stream().limit(50).toList(), rows.size() > 50);
        });
    }
}
