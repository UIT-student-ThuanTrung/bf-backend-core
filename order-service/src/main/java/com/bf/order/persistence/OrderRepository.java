package com.bf.order.persistence;

import com.bf.order.domain.OrderLookup;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.ManualDiscountCalculator;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.RecipeReferenceSet;
import com.bf.order.domain.ServiceFeeCalculator;
import com.bf.order.domain.TakeawayPolicy;
import com.bf.order.domain.VatCalculator;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;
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
        this.transactions = transactions;
        this.json = json;
    }

    public record Stored(Order order, int version, long claimEpoch, List<UUID> refundedItemIds) {
        public Stored(Order order, int version, long claimEpoch) {
            this(order, version, claimEpoch, List.of());
        }
    }

    public Stored create(Order order) {
        return create(order, null);
    }

    public Stored create(Order order, TakeawayPolicy policy) {
        requireScope(order);
        try {
            return transactions.write(sql -> {
                var scope = OrderScopeContext.require();
                OrderShiftSeal.requireWritable(sql, order.shiftId());
                long epoch = 0;
                if (order.orderType() == Order.Type.DINE_IN) {
                    sql.update(
                            "INSERT INTO order_table_epochs(tenant_id,branch_id,table_id,epoch) "
                                    + "VALUES(?,?,?,0) ON CONFLICT DO NOTHING",
                            scope.tenantId(),
                            scope.branchId(),
                            order.tableId());
                    epoch = sql.queryForObject(
                            "UPDATE order_table_epochs SET epoch=epoch+1 "
                                    + "WHERE tenant_id=? AND branch_id=? AND table_id=? RETURNING epoch",
                            Long.class,
                            scope.tenantId(),
                            scope.branchId(),
                            order.tableId());
                } else {
                    if (policy == null) {
                        throw new OrderFailure(503, "BRANCH_POLICY_REQUIRED");
                    }
                    var context = policy.queueContext(scope.tenantId(), scope.branchId(), Instant.now());
                    var allocated = sql.query(
                            """
                            INSERT INTO order_queue_counters(
                                tenant_id,branch_id,business_date,start_value,limit_value,last_value)
                            VALUES(?,?,?,?,?,?) ON CONFLICT(tenant_id,branch_id,business_date) DO UPDATE
                            SET last_value=order_queue_counters.last_value+1
                            WHERE order_queue_counters.start_value=excluded.start_value
                              AND order_queue_counters.limit_value=excluded.limit_value
                              AND order_queue_counters.last_value<order_queue_counters.limit_value
                            RETURNING last_value
                            """,
                            (rs, n) -> rs.getLong(1),
                            scope.tenantId(),
                            scope.branchId(),
                            context.businessDate(),
                            policy.queueStart(),
                            policy.queueLimit(),
                            policy.queueStart());
                    if (allocated.isEmpty()) {
                        var samePolicy = sql.queryForObject(
                                "SELECT start_value=? AND limit_value=? FROM order_queue_counters "
                                        + "WHERE tenant_id=? AND branch_id=? AND business_date=?",
                                Boolean.class,
                                policy.queueStart(),
                                policy.queueLimit(),
                                scope.tenantId(),
                                scope.branchId(),
                                context.businessDate());
                        throw OrderFailure.conflict(
                                Boolean.TRUE.equals(samePolicy)
                                        ? "QUEUE_NUMBER_EXHAUSTED"
                                        : "QUEUE_POLICY_CHANGED");
                    }
                    order.assignQueue(String.format(Locale.ROOT, "%03d", allocated.getFirst()), context);
                }
                sql.update(
                        """
                        INSERT INTO orders(
                            order_id,tenant_id,branch_id,shift_id,table_id,source,status,
                            holds_table,claim_epoch,version,created_by,created_at,
                            order_type,queue_no,business_date,queue_context)
                        VALUES(?,?,?,?,?,?,?,?,?,0,?,?,?,?,?,?::jsonb)
                        """,
                        order.orderId(),
                        scope.tenantId(),
                        scope.branchId(),
                        order.shiftId(),
                        order.tableId(),
                        order.source().name(),
                        order.status().name(),
                        order.holdsTable(),
                        epoch,
                        order.createdBy(),
                        Timestamp.from(order.createdAt()),
                        order.orderType().name(),
                        order.queueNo(),
                        order.queueContext() == null ? null : order.queueContext().businessDate(),
                        order.queueContext() == null ? null : encode(order.queueContext()));
                return new Stored(order, 0, epoch);
            });
        } catch (DuplicateKeyException ex) {
            throw OrderFailure.conflict("ORDER_OR_TABLE_ALREADY_CLAIMED");
        }
    }

    public record QueueCandidate(UUID orderId, String queueNo, UUID shiftId, boolean paid) {}

    public List<OrderLookup> lookup(boolean reviews, String search, int page) {
        var scope = OrderScopeContext.require();
        String query = reviews ? """
                SELECT o.order_id, o.status, t.occurred_at, o.queue_no, s.reference, t.status, t.amount
                FROM orders o JOIN order_vietqr_sessions s USING (tenant_id, branch_id, order_id)
                JOIN order_vietqr_transfers t USING (tenant_id, branch_id, reference)
                WHERE o.tenant_id=? AND o.branch_id=? AND starts_with(t.status,'REVIEW_')
                  AND t.reviewed_at IS NULL AND (starts_with(o.order_id::text,?) OR starts_with(lower(s.reference),?))
                ORDER BY t.occurred_at DESC, t.transaction_id LIMIT 21 OFFSET ?
                """ : """
                SELECT order_id, status, created_at, queue_no, NULL::text, NULL::text, NULL::bigint
                FROM orders WHERE tenant_id=? AND branch_id=?
                  AND (starts_with(order_id::text,?) OR queue_no=?)
                ORDER BY created_at DESC, order_id DESC LIMIT 21 OFFSET ?
                """;
        return transactions.read(sql -> sql.query(query,
                (rs, index) -> new OrderLookup(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getTimestamp(3).toInstant(), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getObject(7, Long.class)),
                scope.tenantId(), scope.branchId(), search, search, page * 20));
    }

    public List<OrderLookup> management(String search, int page, OrderLookup.Filters filter) {
        var scope = OrderScopeContext.require();
        String query = """
                WITH selected AS MATERIALIZED (
                    SELECT o.tenant_id,o.branch_id,o.order_id,o.status,o.created_at,o.queue_no,o.created_by,
                        o.table_id,o.order_type FROM orders o WHERE o.tenant_id=? AND o.branch_id=?
                      AND (starts_with(o.order_id::text,?) OR o.queue_no=?)
                      AND (?::date IS NULL OR o.created_at >= (?::date::timestamp AT TIME ZONE 'Asia/Ho_Chi_Minh'))
                      AND (?::date IS NULL OR o.created_at < ((?::date+1)::timestamp AT TIME ZONE 'Asia/Ho_Chi_Minh'))
                      AND (?::text IS NULL OR o.status=?)
                      AND (?::text IS NULL OR o.order_type=?)
                      AND (?::uuid IS NULL OR o.table_id=?)
                      AND (?::uuid IS NULL OR o.created_by=?)
                      AND ((?::uuid IS NULL AND ?::text IS NULL) OR EXISTS (
                          SELECT 1 FROM order_payments p WHERE p.tenant_id=o.tenant_id AND p.branch_id=o.branch_id
                            AND p.order_id=o.order_id AND p.status='COMPLETED'
                            AND (?::uuid IS NULL OR p.paid_by=?) AND (?::text IS NULL OR p.payment_method=?)))
                    ORDER BY o.created_at DESC, o.order_id DESC LIMIT 21 OFFSET ?
                )
                SELECT s.order_id,s.status,s.created_at,s.queue_no,s.created_by,s.table_id,s.order_type,
                    (SELECT coalesce(sum(i.quantity*(i.unit_price_snapshot+coalesce((
                        SELECT sum((opt->>'priceDeltaSnapshot')::numeric)
                        FROM jsonb_array_elements(i.quote->'options') opt),0))),0)
                     FROM order_items i WHERE i.tenant_id=s.tenant_id AND i.branch_id=s.branch_id
                       AND coalesce(i.billing_order_id,i.order_id)=s.order_id AND i.status<>'CANCELLED') item_total,
                    (SELECT coalesce(jsonb_agg(jsonb_build_object('refundedAt',r.refunded_at,
                        'refundedBy',r.refunded_by,'reason',r.reason,'amount',r.amount,
                        'paymentMethod',r.payment_method) ORDER BY r.refunded_at,r.refund_id),'[]')
                     FROM order_refunds r WHERE r.tenant_id=s.tenant_id AND r.branch_id=s.branch_id
                       AND r.order_id=s.order_id) refunds,
                    (SELECT coalesce(jsonb_agg(jsonb_build_object('occurredAt',e.created_at,
                        'actorId',e.actor_id,'orderItemId',e.payload->>'orderItemId',
                        'reason',e.payload->>'reason') ORDER BY e.created_at,e.event_id),'[]')
                     FROM order_outbox e WHERE e.tenant_id=s.tenant_id AND e.branch_id=s.branch_id
                       AND e.order_id=s.order_id AND e.target='KITCHEN'
                       AND (e.payload->>'action'='ITEM_CANCELLED' OR
                           (e.payload->>'action'='CANCEL_REQUESTED' AND e.acknowledged_at IS NOT NULL))) cancellations,
                    (SELECT jsonb_build_object('occurredAt',op.created_at,'actorId',op.discarded_by,
                            'reason',op.discard_reason)
                     FROM order_operations op WHERE s.status='CANCELLED' AND op.tenant_id=s.tenant_id
                       AND op.branch_id=s.branch_id AND op.order_id=s.order_id
                       -- Legacy operations used the exact digest of DISCARD + newline + JSON UUID.
                       AND (op.discarded_by IS NOT NULL OR op.request_hash =
                            encode(sha256(convert_to('DISCARD'||chr(10)||to_json(s.order_id)::text,'UTF8')),'hex'))
                     ORDER BY op.created_at LIMIT 1) draft_discard
                FROM selected s ORDER BY s.created_at DESC,s.order_id DESC
                """;
        String status = filter.status() == null ? null : filter.status().name();
        String type = filter.orderType() == null ? null : filter.orderType().name();
        return transactions.read(sql -> sql.query(query,
                (rs, index) -> new OrderLookup(rs.getObject("order_id", UUID.class), rs.getString("status"),
                        rs.getTimestamp("created_at").toInstant(), rs.getString("queue_no"), null, null, null,
                        rs.getObject("created_by", UUID.class), rs.getObject("table_id", UUID.class),
                        rs.getString("order_type"), rs.getBigDecimal("item_total"),
                        List.of(decode(rs.getString("refunds"), OrderLookup.RefundEntry[].class)),
                        List.of(decode(rs.getString("cancellations"), OrderLookup.CancelEntry[].class)),
                        rs.getString("draft_discard") == null ? null
                                : decode(rs.getString("draft_discard"), OrderLookup.DraftDiscard.class)),
                scope.tenantId(), scope.branchId(), search, search, filter.from(), filter.from(), filter.to(), filter.to(),
                status, status, type, type, filter.tableId(), filter.tableId(), filter.createdBy(), filter.createdBy(),
                filter.paidBy(), filter.method(), filter.paidBy(), filter.paidBy(), filter.method(), filter.method(), page * 20));
    }

    public List<QueueCandidate> takeawayQueue() {
        var scope = OrderScopeContext.require();
        return transactions.read(sql -> sql.query("""
                SELECT o.order_id, o.queue_no, o.shift_id, o.status='PAID' AS paid
                FROM orders o
                WHERE o.tenant_id=? AND o.branch_id=? AND o.order_type='TAKEAWAY'
                  AND (o.status IN ('DRAFT','PENDING') OR (o.status='PAID' AND o.completed_at IS NULL))
                  AND NOT EXISTS (SELECT 1 FROM order_shift_seals s
                      WHERE s.tenant_id=o.tenant_id AND s.branch_id=o.branch_id AND s.shift_id=o.shift_id)
                ORDER BY o.business_date, o.queue_no::bigint, o.order_id
                """, (rs, index) -> new QueueCandidate(rs.getObject("order_id", UUID.class),
                        rs.getString("queue_no"), rs.getObject("shift_id", UUID.class), rs.getBoolean("paid")),
                scope.tenantId(), scope.branchId()));
    }

    public Stored get(UUID orderId) {
        return transactions.read(sql -> load(sql, orderId, false));
    }

    public void requireNoPendingCancellation(JdbcOperations sql, UUID id) {
        var scope = OrderScopeContext.require();
        if (Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM order_outbox WHERE tenant_id=? AND branch_id=? AND order_id=?
                AND target='KITCHEN' AND payload->>'action'='CANCEL_REQUESTED' AND acknowledged_at IS NULL
                AND last_error IS DISTINCT FROM 'PREPARATION_CHANGED')
                """, Boolean.class, scope.tenantId(), scope.branchId(), id))) {
            throw OrderFailure.conflict("KITCHEN_CHANGE_PENDING");
        }
    }

    public Stored save(Stored prepared, int expectedVersion) {
        requireScope(prepared.order());
        return transactions.write(sql -> save(sql, prepared, expectedVersion));
    }

    /** Outer caller can atomically save domain state, replay result and outbox in one transaction. */
    public Stored save(JdbcOperations sql, Stored prepared, int expectedVersion) {
        var order = prepared.order();
        requireScope(order);
        var scope = OrderScopeContext.require();
        var current = load(sql, order.orderId(), true);
        requireNoPendingCancellation(sql, order.orderId());
        if (current.version() != expectedVersion) {
            throw new OrderFailure(412, "STALE_ORDER_VERSION");
        }
        if ((current.order().status() == Order.Status.PAID
                || current.order().status() == Order.Status.PARTIALLY_REFUNDED)
                && order.status() != current.order().status()
                && order.status() != Order.Status.PARTIALLY_REFUNDED
                && order.status() != Order.Status.REFUNDED) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED");
        }
        if (!current.order().hasCompletedPayment()
                && current.order().finalPayable().compareTo(order.finalPayable()) != 0) {
            sql.update(
                    """
                    UPDATE orders SET bill_count=NULL, bills_confirmed_by=NULL, bills_confirmed_at=NULL
                    WHERE tenant_id=? AND branch_id=? AND order_id=? AND bill_count IS NOT NULL
                    """,
                    scope.tenantId(), scope.branchId(), order.orderId());
        }
        long epoch = current.claimEpoch();
        if (current.order().holdsTable() && !order.holdsTable()) {
            epoch = sql.queryForObject(
                    "UPDATE order_table_epochs SET epoch=epoch+1 "
                            + "WHERE tenant_id=? AND branch_id=? AND table_id=? RETURNING epoch",
                    Long.class,
                    scope.tenantId(),
                    scope.branchId(),
                    order.tableId());
        }
        sql.update(
                "UPDATE orders SET status=?,holds_table=?,claim_epoch=?,paid_snapshot=?::jsonb,"
                        + "version=version+1,completed_at=COALESCE(completed_at,?) "
                        + "WHERE tenant_id=? AND branch_id=? AND order_id=?",
                order.status().name(),
                order.holdsTable(),
                epoch,
                order.paidSnapshot() == null ? null : encode(order.paidSnapshot()),
                order.completed() ? Timestamp.from(Instant.now()) : null,
                scope.tenantId(),
                scope.branchId(),
                order.orderId());
        sql.update(
                """
                UPDATE order_contacts c
                SET contact_expires_at=o.completed_at+(c.contact_retention_days*interval '24 hours')
                FROM orders o WHERE c.tenant_id=? AND c.branch_id=? AND c.order_id=?
                  AND o.tenant_id=c.tenant_id AND o.branch_id=c.branch_id AND o.order_id=c.order_id
                  AND c.contact_expires_at IS NULL AND o.completed_at IS NOT NULL
                """,
                scope.tenantId(),
                scope.branchId(),
                order.orderId());
        // Preserve the original JSON for equivalent quotes. Re-encoding an Instant changes
        // its offset spelling and trips the financial snapshot guard on payment.
        var quotes = current.order().items().stream()
                .collect(Collectors.toMap(Order.Item::orderItemId, Order.Item::quote));
        var retained = new HashSet<UUID>();
        for (var item : order.items()) {
            retained.add(item.orderItemId());
            sql.update(
                    """
                    INSERT INTO order_items(order_item_id,tenant_id,branch_id,order_id,variant_id,quantity,
                        unit_price_snapshot,vat_rate,quote,note,status,created_by,created_at)
                    VALUES(?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?)
                    ON CONFLICT (order_item_id) DO UPDATE SET variant_id=excluded.variant_id,
                        quantity=excluded.quantity,unit_price_snapshot=excluded.unit_price_snapshot,
                        vat_rate=excluded.vat_rate,quote=CASE WHEN ? THEN order_items.quote ELSE excluded.quote END,
                        note=excluded.note,status=excluded.status
                    WHERE order_items.tenant_id=excluded.tenant_id AND order_items.branch_id=excluded.branch_id
                        AND coalesce(order_items.billing_order_id,order_items.order_id)=excluded.order_id
                    """,
                    item.orderItemId(),
                    scope.tenantId(),
                    scope.branchId(),
                    order.orderId(),
                    item.quote().variantId(),
                    item.quantity(),
                    item.quote().unitPriceSnapshot(),
                    item.quote().vatRate(),
                    encode(item.quote()),
                    item.note(),
                    item.status().name(),
                    item.createdBy(),
                    Timestamp.from(item.createdAt()),
                    item.quote().equals(quotes.get(item.orderItemId())));
        }
        for (var old : current.order().items()) {
            if (!retained.contains(old.orderItemId())) {
                if (old.status() != Order.Progress.DRAFT) {
                    throw OrderFailure.conflict("SENT_ITEM_IMMUTABLE");
                }
                sql.update(
                        "DELETE FROM order_items WHERE tenant_id=? AND branch_id=? "
                                + "AND order_id=? AND order_item_id=? AND status='DRAFT'",
                        scope.tenantId(),
                        scope.branchId(),
                        order.orderId(),
                        old.orderItemId());
            }
        }
        var existing = current.order().batches().stream()
                .map(Order.Batch::batchId)
                .collect(Collectors.toSet());
        for (var batch : order.batches()) {
            if (existing.contains(batch.batchId())) {
                continue;
            }
            sql.update(
                    "INSERT INTO order_send_batches VALUES(?,?,?,?,?,?::jsonb)",
                    batch.batchId(),
                    scope.tenantId(),
                    scope.branchId(),
                    order.orderId(),
                    Timestamp.from(batch.committedAt()),
                    encode(batch.financialSnapshot()));
            for (var part : batch.parts()) {
                sql.update(
                        "INSERT INTO order_send_parts VALUES(?,?,?,?,?,?,?,?,?,?::jsonb)",
                        part.partId(),
                        scope.tenantId(),
                        scope.branchId(),
                        order.orderId(),
                        batch.batchId(),
                        part.orderItemId(),
                        part.ticketId(),
                        part.prepAreaId(),
                        part.quantity(),
                        encode(part.references()));
            }
        }

        if (order.orderDiscount() != null) {
            var od = order.orderDiscount();
            sql.update(
                    """
                    INSERT INTO order_discounts(order_id, tenant_id, branch_id, discount_type,
                        requested_value, reason, basis, amount_before_clamp, applied_amount,
                        clamped, created_by, created_at)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT (tenant_id, branch_id, order_id) DO UPDATE SET
                        discount_type=excluded.discount_type, requested_value=excluded.requested_value,
                        reason=excluded.reason, basis=excluded.basis,
                        amount_before_clamp=excluded.amount_before_clamp,
                        applied_amount=excluded.applied_amount, clamped=excluded.clamped
                    """,
                    order.orderId(),
                    scope.tenantId(),
                    scope.branchId(),
                    od.type().name(),
                    od.requestedValue(),
                    od.reason(),
                    od.basis(),
                    od.amountBeforeClamp(),
                    od.appliedAmount(),
                    od.clamped(),
                    od.createdBy(),
                    Timestamp.from(od.createdAt()));
        } else {
            sql.update(
                    "DELETE FROM order_discounts WHERE tenant_id=? AND branch_id=? AND order_id=?",
                    scope.tenantId(),
                    scope.branchId(),
                    order.orderId());
        }

        sql.update(
                "DELETE FROM order_line_discounts WHERE tenant_id=? AND branch_id=? AND order_id=?",
                scope.tenantId(),
                scope.branchId(),
                order.orderId());
        for (var ld : order.lineDiscounts()) {
            sql.update(
                    """
                    INSERT INTO order_line_discounts(order_item_id, order_id, tenant_id, branch_id,
                        discount_type, requested_value, reason, basis, amount_before_clamp,
                        applied_amount, allocated_order_discount, total_discount,
                        remaining_gross, clamped, created_by, created_at)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """,
                    ld.orderItemId(),
                    order.orderId(),
                    scope.tenantId(),
                    scope.branchId(),
                    ld.type().name(),
                    ld.requestedValue(),
                    ld.reason(),
                    ld.basis(),
                    ld.amountBeforeClamp(),
                    ld.appliedAmount(),
                    ld.allocatedOrderDiscount(),
                    ld.totalDiscount(),
                    ld.remainingGross(),
                    ld.clamped(),
                    ld.createdBy(),
                    Timestamp.from(ld.createdAt()));
        }

        if (order.serviceFee() != null) {
            var sf = order.serviceFee();
            sql.update(
                    """
                    INSERT INTO order_service_fees(order_id, tenant_id, branch_id, mode,
                        policy_version, rate, basis, basis_label, amount, applied_at)
                    VALUES(?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT (tenant_id, branch_id, order_id) DO UPDATE SET
                        mode=excluded.mode, policy_version=excluded.policy_version, rate=excluded.rate,
                        basis=excluded.basis, basis_label=excluded.basis_label, amount=excluded.amount,
                        applied_at=excluded.applied_at
                    """,
                    order.orderId(),
                    scope.tenantId(),
                    scope.branchId(),
                    sf.mode().name(),
                    sf.policyVersion(),
                    sf.rate(),
                    sf.basis(),
                    sf.basisLabel(),
                    sf.amount(),
                    Timestamp.from(sf.appliedAt()));
        }

        for (var p : order.payments()) {
            sql.update(
                    """
                    INSERT INTO order_payments(payment_id, tenant_id, branch_id, order_id,
                        payment_method, amount, status, transaction_reference, paid_by, paid_at)
                    VALUES(?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT (payment_id) DO UPDATE SET status=excluded.status
                    """,
                    p.paymentId(),
                    scope.tenantId(),
                    scope.branchId(),
                    order.orderId(),
                    p.paymentMethod(),
                    p.amount(),
                    p.status(),
                    p.transactionReference(),
                    p.paidBy(),
                    Timestamp.from(p.paidAt()));
        }

        return new Stored(order, expectedVersion + 1, epoch);
    }

    public Stored load(JdbcOperations sql, UUID id, boolean lock) {
        var scope = OrderScopeContext.require();
        var rows = sql.query(
                "SELECT * FROM orders WHERE tenant_id=? AND branch_id=? AND order_id=?"
                        + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> header(rs),
                scope.tenantId(),
                scope.branchId(),
                id);
        if (rows.isEmpty()) {
            throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
        }
        var header = rows.getFirst();
        var items = sql.query(
                "SELECT * FROM order_items WHERE tenant_id=? AND branch_id=? AND coalesce(billing_order_id,order_id)=? "
                        + "ORDER BY created_at,order_item_id",
                (rs, n) -> new Order.Item(
                        rs.getObject("order_item_id", UUID.class),
                        decode(rs.getString("quote"), Order.Quote.class),
                        rs.getInt("quantity"),
                        rs.getString("note"),
                        Order.Progress.valueOf(rs.getString("status")),
                        rs.getObject("created_by", UUID.class),
                        rs.getTimestamp("created_at").toInstant()),
                scope.tenantId(),
                scope.branchId(),
                id);
        var batches = sql.query(
                """
                SELECT b.* FROM order_send_batches b WHERE b.tenant_id=? AND b.branch_id=?
                AND EXISTS (SELECT 1 FROM order_send_parts p
                    JOIN order_items i USING(tenant_id,branch_id,order_id,order_item_id)
                    WHERE p.tenant_id=b.tenant_id AND p.branch_id=b.branch_id AND p.batch_id=b.batch_id
                    AND coalesce(i.billing_order_id,i.order_id)=?)
                ORDER BY b.committed_at,b.batch_id
                """,
                (rs, n) -> {
                    UUID batchId = rs.getObject("batch_id", UUID.class);
                    var parts = sql.query(
                            """
                            SELECT p.* FROM order_send_parts p
                            JOIN order_items i USING(tenant_id,branch_id,order_id,order_item_id)
                            WHERE p.tenant_id=? AND p.branch_id=? AND coalesce(i.billing_order_id,i.order_id)=?
                            AND p.batch_id=? ORDER BY p.part_id
                            """,
                            (part, p) -> new Order.Part(
                                    part.getObject("part_id", UUID.class),
                                    part.getObject("order_item_id", UUID.class),
                                    part.getObject("ticket_id", UUID.class),
                                    part.getObject("prep_area_id", UUID.class),
                                    part.getInt("quantity"),
                                    decode(part.getString("recipe_reference_set"), RecipeReferenceSet.class)),
                            scope.tenantId(),
                            scope.branchId(),
                            id,
                            batchId);
                    return new Order.Batch(
                            batchId,
                            rs.getTimestamp("committed_at").toInstant(),
                            parts,
                            decode(rs.getString("financial_snapshot"), VatCalculator.Snapshot.class));
                },
                scope.tenantId(),
                scope.branchId(),
                id);

        var orderDiscountRows = sql.query(
                "SELECT * FROM order_discounts WHERE tenant_id=? AND branch_id=? AND order_id=?",
                (rs, n) -> new Order.OrderDiscount(
                        ManualDiscountCalculator.AdjustmentType.valueOf(rs.getString("discount_type")),
                        rs.getBigDecimal("requested_value"),
                        rs.getString("reason"),
                        rs.getBigDecimal("basis"),
                        rs.getBigDecimal("amount_before_clamp"),
                        rs.getBigDecimal("applied_amount"),
                        rs.getBoolean("clamped"),
                        rs.getObject("created_by", UUID.class),
                        rs.getTimestamp("created_at").toInstant()),
                scope.tenantId(),
                scope.branchId(),
                id);
        var orderDiscount = orderDiscountRows.isEmpty() ? null : orderDiscountRows.getFirst();

        var lineDiscounts = sql.query(
                "SELECT * FROM order_line_discounts WHERE tenant_id=? AND branch_id=? AND order_id=?",
                (rs, n) -> new Order.LineDiscount(
                        rs.getObject("order_item_id", UUID.class),
                        ManualDiscountCalculator.AdjustmentType.valueOf(rs.getString("discount_type")),
                        rs.getBigDecimal("requested_value"),
                        rs.getString("reason"),
                        rs.getBigDecimal("basis"),
                        rs.getBigDecimal("amount_before_clamp"),
                        rs.getBigDecimal("applied_amount"),
                        rs.getBigDecimal("allocated_order_discount"),
                        rs.getBigDecimal("total_discount"),
                        rs.getBigDecimal("remaining_gross"),
                        rs.getBoolean("clamped"),
                        rs.getObject("created_by", UUID.class),
                        rs.getTimestamp("created_at").toInstant()),
                scope.tenantId(),
                scope.branchId(),
                id);

        var feeRows = sql.query(
                "SELECT * FROM order_service_fees WHERE tenant_id=? AND branch_id=? AND order_id=?",
                (rs, n) -> new Order.ServiceFee(
                        ServiceFeeCalculator.Mode.valueOf(rs.getString("mode")),
                        rs.getString("policy_version"),
                        rs.getBigDecimal("rate"),
                        rs.getBigDecimal("basis"),
                        rs.getString("basis_label"),
                        rs.getBigDecimal("amount"),
                        rs.getTimestamp("applied_at").toInstant()),
                scope.tenantId(),
                scope.branchId(),
                id);
        var serviceFee = feeRows.isEmpty() ? null : feeRows.getFirst();

        var payments = sql.query(
                "SELECT * FROM order_payments WHERE tenant_id=? AND branch_id=? AND order_id=? "
                        + "ORDER BY paid_at,payment_id",
                (rs, n) -> new Order.Payment(
                        rs.getObject("payment_id", UUID.class),
                        rs.getString("payment_method"),
                        rs.getBigDecimal("amount"),
                        rs.getString("status"),
                        rs.getString("transaction_reference"),
                        rs.getObject("paid_by", UUID.class),
                        rs.getTimestamp("paid_at").toInstant()),
                scope.tenantId(),
                scope.branchId(),
                id);

        var order = header.order();
        return new Stored(
                Order.restore(
                        id,
                        scope.tenantId(),
                        scope.branchId(),
                        order.shiftId(),
                        order.tableId(),
                        order.createdBy(),
                        order.createdAt(),
                        order.source(),
                        order.status(),
                        order.holdsTable(),
                        items,
                        batches,
                        order.paidSnapshot(),
                        order.orderType(),
                        order.queueNo(),
                        order.queueContext(),
                        orderDiscount,
                        lineDiscounts,
                        serviceFee,
                        payments),
                header.version(),
                header.claimEpoch(),
                order.status() == Order.Status.PARTIALLY_REFUNDED || order.status() == Order.Status.REFUNDED
                        ? sql.queryForList("SELECT unnest(order_item_ids) FROM order_refunds "
                                + "WHERE tenant_id=? AND branch_id=? AND order_id=? ORDER BY refunded_at,refund_id",
                                UUID.class, scope.tenantId(), scope.branchId(), id)
                        : List.of());
    }

    private Stored header(ResultSet rs) throws SQLException {
        String paidSnapshotJson = rs.getString("paid_snapshot");
        String queueContextJson = rs.getString("queue_context");
        var order = Order.restore(
                rs.getObject("order_id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("branch_id", UUID.class),
                rs.getObject("shift_id", UUID.class),
                rs.getObject("table_id", UUID.class),
                rs.getObject("created_by", UUID.class),
                rs.getTimestamp("created_at").toInstant(),
                Order.Source.valueOf(rs.getString("source")),
                Order.Status.valueOf(rs.getString("status")),
                rs.getBoolean("holds_table"),
                List.of(),
                List.of(),
                paidSnapshotJson == null ? null : decode(paidSnapshotJson, VatCalculator.Snapshot.class),
                Order.Type.valueOf(rs.getString("order_type")),
                rs.getString("queue_no"),
                queueContextJson == null ? null : decode(queueContextJson, TakeawayPolicy.QueueContext.class));
        return new Stored(order, rs.getInt("version"), rs.getLong("claim_epoch"));
    }

    public String encode(Object value) {
        return json.writeValueAsString(value);
    }

    public <T> T decode(String value, Class<T> type) {
        return json.readValue(value, type);
    }

    private void requireScope(Order order) {
        var scope = OrderScopeContext.require();
        if (!scope.tenantId().equals(order.tenantId()) || !scope.branchId().equals(order.branchId())) {
            throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
        }
    }
}
