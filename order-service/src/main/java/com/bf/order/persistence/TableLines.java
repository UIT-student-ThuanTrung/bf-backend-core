package com.bf.order.persistence;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.persistence.OrderRepository.Stored;

import org.springframework.jdbc.core.JdbcOperations;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

public final class TableLines {
    private TableLines() {}

    public record Action(
            String kind, UUID actor, UUID source, UUID target, UUID fromTable, UUID toTable, List<UUID> lines) {}

    public record Route(
            String action,
            UUID eventId,
            UUID orderId,
            UUID orderItemId,
            UUID oldTableId,
            UUID newTableId,
            String oldTableName,
            String newTableName,
            long revision) {}

    public static void check(Order order, boolean movingWholeTable) {
        if (order.hasCompletedPayment()) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        }
        if (!order.holdsTable() || order.orderType() != Order.Type.DINE_IN
                || (order.status() != Order.Status.DRAFT && order.status() != Order.Status.PENDING)) {
            throw OrderFailure.conflict("ORDER_NOT_TRANSFERABLE");
        }
        if (!movingWholeTable && (order.orderDiscount() != null
                || !order.lineDiscounts().isEmpty() || order.serviceFee() != null)) {
            throw OrderFailure.conflict("TRANSFER_REQUIRES_UNADJUSTED_ORDER");
        }
    }

    public static List<Order.Item> select(Order source, List<UUID> selected, boolean split) {
        var active = source.items().stream().filter(i -> i.status() != Order.Progress.CANCELLED).toList();
        if (active.isEmpty()) {
            throw OrderFailure.conflict("EMPTY_TRANSFER");
        }
        if (selected == null) {
            return active;
        }
        var ids = new HashSet<>(selected);
        var lines = active.stream().filter(i -> ids.contains(i.orderItemId())).toList();
        if (lines.isEmpty() || lines.size() != selected.size()) {
            throw new OrderFailure(400, "INVALID_TRANSFER_LINES");
        }
        if (split && lines.size() == active.size()) {
            throw OrderFailure.conflict("CANNOT_SPLIT_ALL_ITEMS");
        }
        return lines;
    }

    public static Route relocate(
            JdbcOperations sql, Order.Item item, UUID source, UUID target,
            UUID fromTable, UUID toTable, String previous, String destination) {
        var scope = OrderScopeContext.require();
        // Drafts have no production parts. Sent lines retain every original FK and batch snapshot.
        if (item.status() == Order.Progress.DRAFT) {
            if (!source.equals(target) && sql.update(
                    """
                    UPDATE order_items SET order_id=? WHERE tenant_id=? AND branch_id=?
                      AND order_id=? AND order_item_id=? AND status='DRAFT'
                    """,
                    target, scope.tenantId(), scope.branchId(), source, item.orderItemId()) != 1) {
                throw OrderFailure.conflict("STALE_TRANSFER_LINE");
            }
            return null;
        }
        var route = sql.queryForObject(
                """
                UPDATE order_items SET billing_order_id=?,table_revision=table_revision+1
                WHERE tenant_id=? AND branch_id=? AND coalesce(billing_order_id,order_id)=?
                  AND order_item_id=? RETURNING order_id,table_revision
                """,
                (rs, n) -> new Route(
                        "TABLE_MOVED", UUID.randomUUID(), rs.getObject(1, UUID.class), item.orderItemId(),
                        fromTable, toTable, previous, destination, rs.getLong(2)),
                target, scope.tenantId(), scope.branchId(), source, item.orderItemId());
        return item.status() == Order.Progress.SERVED || item.status() == Order.Progress.CANCELLED ? null : route;
    }

    public static Stored finish(JdbcOperations sql, OrderRepository repository, Stored before, boolean emptied) {
        var scope = OrderScopeContext.require();
        var id = before.order().orderId();
        sql.update(
                """
                UPDATE orders o SET status=CASE WHEN ? THEN 'CANCELLED'
                  WHEN EXISTS(SELECT 1 FROM order_items i WHERE i.tenant_id=o.tenant_id AND i.branch_id=o.branch_id
                    AND coalesce(i.billing_order_id,i.order_id)=o.order_id AND i.status <> 'DRAFT')
                  THEN 'PENDING' ELSE 'DRAFT' END,
                  bill_count=NULL,bills_confirmed_at=NULL,bills_confirmed_by=NULL
                WHERE tenant_id=? AND branch_id=? AND order_id=?
                """,
                emptied, scope.tenantId(), scope.branchId(), id);
        var updated = repository.load(sql, id, true);
        if (emptied) {
            updated.order().releaseTable();
        }
        return repository.save(sql, updated, before.version());
    }
}
