package com.bf.order.persistence;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** UC-36. Serialize closing with orders submitted after the remote OPEN check. */
@Component
public class OrderShiftSeal {
    private final OrderTransactionExecutor transactions;

    public OrderShiftSeal(OrderTransactionExecutor transactions) {
        this.transactions = transactions;
    }

    public record Summary(
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            long orders,
            long cancelled,
            long dineInOrders,
            long takeawayOrders,
            BigDecimal cash,
            BigDecimal vietqr,
            BigDecimal card,
            BigDecimal other,
            BigDecimal discounts,
            BigDecimal refunds) {}

    private static void lock(JdbcOperations sql, UUID shift) {
        var scope = OrderScopeContext.requireTenantBranch();
        String key = "shift:" + scope.tenantId() + ":" + scope.branchId() + ":" + shift;
        sql.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?,0))", (rs, n) -> true, key);
    }

    public static void requireWritable(JdbcOperations sql, UUID shift) {
        lock(sql, shift);
        var scope = OrderScopeContext.requireTenantBranch();
        if (Boolean.TRUE.equals(
                sql.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM order_shift_seals WHERE tenant_id=? AND"
                                + " branch_id=? AND shift_id=?)",
                        Boolean.class,
                        scope.tenantId(),
                        scope.branchId(),
                        shift))) {
            throw OrderFailure.conflict("SHIFT_SEALED");
        }
    }

    public record Blocker(UUID orderId, UUID tableId, String queueNo, String reason) {}

    public record Blockers(UUID tenantId, UUID branchId, UUID shiftId, List<Blocker> orders, boolean more) {}

    public static final class PendingOrders extends OrderFailure {
        private final Blockers details;

        PendingOrders(Blockers details) {
            super(409, "SHIFT_ORDERS_PENDING");
            this.details = details;
        }

        public Blockers details() {
            return details;
        }
    }

    public Summary seal(UUID shift) {
        return summary(shift, true);
    }

    public Summary summary(UUID shift, boolean seal) {
        var scope = OrderScopeContext.requireTenantBranch();
        return transactions.write(
                sql -> {
                    lock(sql, shift);
                    // Read the blockers under the same shift lock as the seal decision.
                    var blockers = sql.query(
                            """
                            SELECT o.order_id, o.table_id, o.queue_no,
                                   CASE WHEN o.status = 'DRAFT' THEN 'DRAFT'
                                        WHEN o.status = 'PENDING' THEN 'PENDING'
                                        ELSE 'POSTING' END AS reason
                            FROM orders o
                            WHERE o.tenant_id=? AND o.branch_id=? AND o.shift_id=?
                              AND (o.status IN ('DRAFT','PENDING') OR EXISTS (
                                SELECT 1 FROM order_outbox e
                                WHERE (e.tenant_id,e.branch_id,e.order_id)=(o.tenant_id,o.branch_id,o.order_id)
                                AND e.target='CASHFLOW' AND e.acknowledged_at IS NULL))
                            ORDER BY (o.status IN ('DRAFT','PENDING')) DESC, o.created_at, o.order_id
                            LIMIT 51
                            """,
                            (rs, n) -> new Blocker(rs.getObject("order_id", UUID.class),
                                    rs.getObject("table_id", UUID.class), rs.getString("queue_no"),
                                    rs.getString("reason")),
                            scope.tenantId(), scope.branchId(), shift);
                    if (!blockers.isEmpty()) {
                        throw new PendingOrders(new Blockers(scope.tenantId(), scope.branchId(), shift,
                                blockers.stream().limit(50).toList(), blockers.size() > 50));
                    }
                    if (seal) {
                        sql.update(
                                """
                                INSERT INTO order_shift_seals(tenant_id,branch_id,shift_id)
                                VALUES(?,?,?) ON CONFLICT DO NOTHING
                                """,
                                scope.tenantId(),
                                scope.branchId(),
                                shift);
                    }
                    return sql.queryForObject(
                            """
                            WITH scoped AS (
                                SELECT tenant_id,branch_id,order_id,status,order_type FROM orders
                                WHERE tenant_id=? AND branch_id=? AND shift_id=?
                            ), paid AS (SELECT * FROM scoped WHERE status IN ('PAID','PARTIALLY_REFUNDED','REFUNDED'))
                            SELECT (SELECT count(*) FROM scoped),
                                   (SELECT count(*) FROM scoped WHERE status='CANCELLED'),
                                   (SELECT count(*) FROM scoped WHERE order_type='DINE_IN'),
                                   (SELECT count(*) FROM scoped WHERE order_type='TAKEAWAY'),
                                   coalesce(sum(amount) FILTER (WHERE payment_method='CASH'),0),
                                   coalesce(sum(amount) FILTER (WHERE payment_method='VIETQR'),0),
                                   coalesce(sum(amount) FILTER (WHERE payment_method='CARD'),0),
                                   coalesce(sum(amount) FILTER (WHERE payment_method='OTHER'),0),
                                   (SELECT coalesce(sum(total_discount),0) FROM order_line_discounts
                                      JOIN paid USING(tenant_id,branch_id,order_id)),
                                   (SELECT coalesce(sum(amount),0) FROM order_refunds
                                      JOIN paid USING(tenant_id,branch_id,order_id))
                            FROM order_payments p JOIN paid USING(tenant_id,branch_id,order_id)
                            WHERE p.status='COMPLETED'
                            """,
                            (rs, n) ->
                                    new Summary(
                                            scope.tenantId(),
                                            scope.branchId(),
                                            shift,
                                            rs.getLong(1),
                                            rs.getLong(2),
                                            rs.getLong(3),
                                            rs.getLong(4),
                                            rs.getBigDecimal(5),
                                            rs.getBigDecimal(6),
                                            rs.getBigDecimal(7),
                                            rs.getBigDecimal(8),
                                            rs.getBigDecimal(9),
                                            rs.getBigDecimal(10)),
                            scope.tenantId(),
                            scope.branchId(),
                            shift);
                });
    }
}
