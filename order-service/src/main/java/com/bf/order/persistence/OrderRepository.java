package com.bf.order.persistence;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** SQL is always executed by the scoped transaction executor, including idempotency and jobs. */
@Repository
public class OrderRepository {
    private final OrderTransactionExecutor transactions;
    private final JsonMapper json;
    public OrderRepository(OrderTransactionExecutor transactions, JsonMapper json) {
        this.transactions = transactions; this.json = json;
    }
    public record Stored(Order order, int version, long claimEpoch) {}

    public Stored create(Order order) {
        requireScope(order);
        try {
            return transactions.write(sql -> {
                var scope = OrderScopeContext.require();
                sql.update("INSERT INTO order_table_epochs(tenant_id,branch_id,table_id,epoch) VALUES(?,?,?,0) ON CONFLICT DO NOTHING",
                        scope.tenantId(), scope.branchId(), order.tableId());
                long epoch = sql.queryForObject("UPDATE order_table_epochs SET epoch=epoch+1 WHERE tenant_id=? AND branch_id=? AND table_id=? RETURNING epoch",
                        Long.class, scope.tenantId(), scope.branchId(), order.tableId());
                sql.update("""
                    INSERT INTO orders(order_id,tenant_id,branch_id,shift_id,table_id,source,status,holds_table,claim_epoch,version,created_by,created_at)
                    VALUES(?,?,?,?,?,?,?,?,?,0,?,?)
                    """, order.orderId(), scope.tenantId(), scope.branchId(), order.shiftId(), order.tableId(),
                        order.source().name(), order.status().name(), order.holdsTable(), epoch, order.createdBy(), java.sql.Timestamp.from(order.createdAt()));
                return new Stored(order, 0, epoch);
            });
        } catch (DuplicateKeyException ex) { throw OrderFailure.conflict("ORDER_OR_TABLE_ALREADY_CLAIMED"); }
    }
    public Stored get(UUID orderId) { return transactions.read(sql -> load(sql, orderId, false)); }

    public Stored save(Stored prepared, int expectedVersion) {
        requireScope(prepared.order());
        return transactions.write(sql -> save(sql, prepared, expectedVersion));
    }
    /** Outer caller can atomically save domain state, replay result and outbox in one transaction. */
    public Stored save(JdbcOperations sql, Stored prepared, int expectedVersion) {
        var order = prepared.order(); requireScope(order);
        var scope = OrderScopeContext.require();
        var current = load(sql, order.orderId(), true);
        if (current.version() != expectedVersion) throw new OrderFailure(412, "STALE_ORDER_VERSION");
        // Payment status may only be written through the future authenticated Payment integration.
        if (current.order().status() == Order.Status.PAID && order.status() != Order.Status.PAID)
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED");
        long epoch = current.claimEpoch();
        if (current.order().holdsTable() && !order.holdsTable()) {
            epoch = sql.queryForObject("UPDATE order_table_epochs SET epoch=epoch+1 WHERE tenant_id=? AND branch_id=? AND table_id=? RETURNING epoch",
                    Long.class, scope.tenantId(), scope.branchId(), order.tableId());
        }
        sql.update("UPDATE orders SET status=?,holds_table=?,claim_epoch=?,paid_snapshot=?::jsonb,version=version+1 WHERE tenant_id=? AND branch_id=? AND order_id=?",
                order.status().name(), order.holdsTable(), epoch, order.paidSnapshot() == null ? null : encode(order.paidSnapshot()),
                scope.tenantId(), scope.branchId(), order.orderId());
        var retained = new HashSet<UUID>();
        for (var item : order.items()) {
            retained.add(item.orderItemId());
            sql.update("""
                INSERT INTO order_items(order_item_id,tenant_id,branch_id,order_id,variant_id,quantity,
                    unit_price_snapshot,vat_rate,quote,note,status,created_by,created_at)
                VALUES(?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?)
                ON CONFLICT (order_item_id) DO UPDATE SET variant_id=excluded.variant_id,quantity=excluded.quantity,
                    unit_price_snapshot=excluded.unit_price_snapshot,vat_rate=excluded.vat_rate,
                    quote=excluded.quote,note=excluded.note,status=excluded.status
                WHERE order_items.tenant_id=excluded.tenant_id AND order_items.branch_id=excluded.branch_id
                    AND order_items.order_id=excluded.order_id
                """, item.orderItemId(), scope.tenantId(), scope.branchId(), order.orderId(), item.quote().variantId(),
                    item.quantity(), item.quote().unitPriceSnapshot(), item.quote().vatRate(), encode(item.quote()), item.note(),
                    item.status().name(), item.createdBy(), java.sql.Timestamp.from(item.createdAt()));
        }
        for (var old : current.order().items()) {
            if (!retained.contains(old.orderItemId())) {
                if (old.status() != Order.Progress.DRAFT) throw OrderFailure.conflict("SENT_ITEM_IMMUTABLE");
                sql.update("DELETE FROM order_items WHERE tenant_id=? AND branch_id=? AND order_id=? AND order_item_id=? AND status='DRAFT'",
                        scope.tenantId(), scope.branchId(), order.orderId(), old.orderItemId());
            }
        }
        var existing = current.order().batches().stream().map(Order.Batch::batchId).collect(java.util.stream.Collectors.toSet());
        for (var batch : order.batches()) {
            if (existing.contains(batch.batchId())) continue;
            sql.update("INSERT INTO order_send_batches VALUES(?,?,?,?,?,?::jsonb)", batch.batchId(), scope.tenantId(), scope.branchId(),
                    order.orderId(), java.sql.Timestamp.from(batch.committedAt()), encode(batch.financialSnapshot()));
            for (var part : batch.parts())
                sql.update("INSERT INTO order_send_parts VALUES(?,?,?,?,?,?,?,?,?,?::jsonb)", part.partId(), scope.tenantId(), scope.branchId(),
                        order.orderId(), batch.batchId(), part.orderItemId(), part.ticketId(), part.prepAreaId(), part.quantity(), encode(part.references()));
        }
        return new Stored(order, expectedVersion + 1, epoch);
    }

    public Stored load(JdbcOperations sql, UUID id, boolean lock) {
        var scope = OrderScopeContext.require();
        var rows = sql.query("SELECT * FROM orders WHERE tenant_id=? AND branch_id=? AND order_id=?" + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> header(rs), scope.tenantId(), scope.branchId(), id);
        if (rows.isEmpty()) throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
        var header = rows.getFirst();
        var items = sql.query("SELECT * FROM order_items WHERE tenant_id=? AND branch_id=? AND order_id=? ORDER BY created_at,order_item_id",
                (rs, n) -> new Order.Item(rs.getObject("order_item_id", UUID.class), decode(rs.getString("quote"), Order.Quote.class),
                        rs.getInt("quantity"), rs.getString("note"), Order.Progress.valueOf(rs.getString("status")),
                        rs.getObject("created_by", UUID.class), rs.getTimestamp("created_at").toInstant()), scope.tenantId(), scope.branchId(), id);
        var batches = sql.query("SELECT * FROM order_send_batches WHERE tenant_id=? AND branch_id=? AND order_id=? ORDER BY committed_at,batch_id",
                (rs, n) -> {
                    UUID batchId = rs.getObject("batch_id", UUID.class);
                    var parts = sql.query("SELECT * FROM order_send_parts WHERE tenant_id=? AND branch_id=? AND order_id=? AND batch_id=? ORDER BY part_id",
                            (part, p) -> new Order.Part(part.getObject("part_id", UUID.class), part.getObject("order_item_id", UUID.class),
                                    part.getObject("ticket_id", UUID.class), part.getObject("prep_area_id", UUID.class), part.getInt("quantity"),
                                    decode(part.getString("recipe_reference_set"), RecipeReferenceSet.class)), scope.tenantId(), scope.branchId(), id, batchId);
                    return new Order.Batch(batchId, rs.getTimestamp("committed_at").toInstant(), parts,
                            decode(rs.getString("financial_snapshot"), VatCalculator.Snapshot.class));
                }, scope.tenantId(), scope.branchId(), id);
        var order = header.order();
        return new Stored(Order.restore(id, scope.tenantId(), scope.branchId(), order.shiftId(), order.tableId(), order.createdBy(),
                order.createdAt(), order.source(), order.status(), order.holdsTable(), items, batches, order.paidSnapshot()), header.version(), header.claimEpoch());
    }
    private Stored header(ResultSet rs) throws SQLException {
        var order = Order.restore(rs.getObject("order_id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("branch_id", UUID.class),
                rs.getObject("shift_id", UUID.class), rs.getObject("table_id", UUID.class), rs.getObject("created_by", UUID.class),
                rs.getTimestamp("created_at").toInstant(), Order.Source.valueOf(rs.getString("source")), Order.Status.valueOf(rs.getString("status")),
                rs.getBoolean("holds_table"), List.of(), List.of(), rs.getString("paid_snapshot") == null ? null : decode(rs.getString("paid_snapshot"), VatCalculator.Snapshot.class));
        return new Stored(order, rs.getInt("version"), rs.getLong("claim_epoch"));
    }
    public String encode(Object value) { return json.writeValueAsString(value); }
    public <T> T decode(String value, Class<T> type) { return json.readValue(value, type); }
    private void requireScope(Order order) {
        var scope = OrderScopeContext.require();
        if (!scope.tenantId().equals(order.tenantId()) || !scope.branchId().equals(order.branchId()))
            throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
    }
}
