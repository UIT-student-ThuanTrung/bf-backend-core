package com.bf.order.repository;

import com.bf.order.domain.Order.Status;
import com.bf.order.domain.Order.Type;
import com.bf.order.dto.response.OrderHistoryEntry;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.security.TenantBranchScope;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Repository;

@Repository
public class OrderHistoryRepository {
    private final OrderTransactionExecutor transactions;

    public OrderHistoryRepository(OrderTransactionExecutor transactions) {
        this.transactions = transactions;
    }

    public List<OrderHistoryEntry> recent(TenantBranchScope scope, int limit, long offset) {
        return transactions.read(sql -> sql.query("""
                SELECT o.order_id, o.status, o.order_type, o.queue_no, o.created_at,
                       COALESCE((SELECT SUM(p.amount) FROM order_payments p
                                 WHERE p.tenant_id = o.tenant_id AND p.branch_id = o.branch_id
                                   AND p.order_id = o.order_id AND p.status = 'COMPLETED'), 0) AS paid_total
                FROM orders o
                WHERE o.tenant_id = ? AND o.branch_id = ?
                ORDER BY o.created_at DESC, o.order_id DESC
                LIMIT ? OFFSET ?
                """, (row, index) -> new OrderHistoryEntry(
                        row.getObject("order_id", UUID.class),
                        Status.valueOf(row.getString("status")),
                        Type.valueOf(row.getString("order_type")),
                        row.getString("queue_no"),
                        row.getTimestamp("created_at").toInstant(),
                        row.getBigDecimal("paid_total")),
                scope.tenantId(), scope.branchId(), limit, offset));
    }
}
