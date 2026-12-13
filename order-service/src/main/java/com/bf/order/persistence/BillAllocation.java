package com.bf.order.persistence;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.EqualBills;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;

import jakarta.validation.constraints.NotNull;

import org.springframework.jdbc.core.JdbcOperations;

import java.math.BigDecimal;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Caller holds the order row lock through validation and posting. */
public final class BillAllocation {
    private BillAllocation() {}

    public record Breakdown(
            @NotNull int version,
            @NotNull int people,
            @NotNull BigDecimal total,
            @NotNull Map<Integer, BigDecimal> paid) {}

    public static void confirm(JdbcOperations sql, Order order, int people) {
        var scope = OrderScopeContext.require();
        if (sql.update(
                        """
                        UPDATE orders SET bill_count=?, bills_confirmed_by=?, bills_confirmed_at=CURRENT_TIMESTAMP
                        WHERE tenant_id=? AND branch_id=? AND order_id=?
                        """,
                        people, scope.userId(), scope.tenantId(), scope.branchId(), order.orderId())
                != 1) {
            throw OrderFailure.conflict("BILL_ALLOCATION_CHANGED");
        }
    }

    public static Breakdown read(JdbcOperations sql, OrderRepository.Stored stored) {
        var scope = OrderScopeContext.require();
        var id = stored.order().orderId();
        var people = sql.queryForObject(
                "SELECT coalesce(bill_count,0) FROM orders WHERE tenant_id=? AND branch_id=? AND order_id=?",
                Integer.class, scope.tenantId(), scope.branchId(), id);
        Map<Integer, BigDecimal> paid = new TreeMap<>();
        if (people != null && people > 0) {
            sql.query(
                    """
                    SELECT bill_number,sum(amount) FROM order_payments
                    WHERE tenant_id=? AND branch_id=? AND order_id=? AND status='COMPLETED'
                    AND bill_number IS NOT NULL GROUP BY bill_number
                    """,
                    rs -> {
                        paid.put(rs.getInt(1), rs.getBigDecimal(2));
                    },
                    scope.tenantId(), scope.branchId(), id);
        }
        return new Breakdown(stored.version(), people, stored.order().finalPayable(), paid);
    }

    public static Integer lastBill(Breakdown state) {
        if (state.people() == 0) {
            return null;
        }
        var bills = new EqualBills(state.total(), state.people());
        int closed = 0;
        long remaining = (long) state.people() * (state.people() + 1L) / 2;
        for (var row : state.paid().entrySet()) {
            if (bills.amount(row.getKey()).compareTo(row.getValue()) == 0) {
                remaining -= row.getKey();
                closed++;
            }
        }
        if (closed != state.people() - 1) {
            throw OrderFailure.conflict("VIETQR_REQUIRES_LAST_BILL");
        }
        return Math.toIntExact(remaining);
    }

    public static void assign(
            JdbcOperations sql, OrderRepository.Stored saved, UUID paymentId, BigDecimal amount,
            Integer selected, boolean bank) {
        var state = read(sql, saved);
        if (state.people() == 0) {
            if (selected != null) {
                throw OrderFailure.conflict("BILLS_NOT_CONFIRMED");
            }
            return;
        }
        Integer number = bank ? lastBill(state) : selected;
        if (number == null) {
            throw OrderFailure.conflict("BILL_NUMBER_REQUIRED");
        }
        var limit = new EqualBills(state.total(), state.people()).amount(number);
        var balance = limit.subtract(state.paid().getOrDefault(number, BigDecimal.ZERO));
        if (amount.compareTo(balance) > 0 || (bank && amount.compareTo(balance) != 0)) {
            throw OrderFailure.conflict("PAYMENT_EXCEEDS_BILL_BALANCE");
        }
        var scope = OrderScopeContext.require();
        if (sql.update(
                        """
                        UPDATE order_payments SET bill_number=?
                        WHERE tenant_id=? AND branch_id=? AND order_id=? AND payment_id=?
                          AND bill_number IS NULL AND status='COMPLETED'
                        """,
                        number, scope.tenantId(), scope.branchId(), saved.order().orderId(), paymentId)
                != 1) {
            throw OrderFailure.conflict("BILL_ALLOCATION_CHANGED");
        }
    }
}
