package com.bf.cashflow;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.UUID;

/** Persistence facts for Order income; the caller owns the posting transaction and decisions. */
@Repository
public class OrderPaymentStore {
    public record Posting(
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            UUID sourceId,
            UUID eventId,
            String fund,
            BigDecimal amount,
            String payload) {}

    public record Replay(boolean present, boolean matches) {}

    private final JdbcTemplate jdbc;

    public OrderPaymentStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void prepare(Posting posting) {
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select rolsuper or rolbypassrls from pg_roles where rolname=current_user",
                        Boolean.class))) {
            throw new IllegalStateException("Cashflow runtime cannot bypass RLS");
        }
        jdbc.queryForObject(
                "select set_config('app.tenant_id',?,true)",
                String.class,
                posting.tenantId().toString());
        jdbc.queryForObject(
                "select set_config('app.branch_id',?,true)",
                String.class,
                posting.branchId().toString());
        // The legacy inbox event identity is global. Keep this lock before the scoped payment lock.
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "cashflow-event:" + posting.eventId());
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "order-payment:" + posting.tenantId() + ":" + posting.sourceId());
    }

    public Replay eventReplay(Posting posting) {
        var rows =
                jdbc.query(
                        """
                        SELECT payload = ?::jsonb FROM cashflow_inbox
                        WHERE tenant_id=? AND branch_id=? AND event_id=? AND source_type='ORDER_PAYMENT'
                        """,
                        (rs, n) -> rs.getBoolean(1),
                        posting.payload(),
                        posting.tenantId(),
                        posting.branchId(),
                        posting.eventId());
        return rows.isEmpty() ? new Replay(false, false) : new Replay(true, rows.getFirst());
    }

    public Replay paymentReplay(Posting posting) {
        var rows =
                jdbc.query(
                        """
                        SELECT e.branch_id=? AND e.shift_id=? AND e.fund=? AND e.direction='IN' AND e.amount=?
                            AND i.source_type='ORDER_PAYMENT'
                            AND (i.payload - 'eventId') = (?::jsonb - 'eventId') AS matches
                        FROM cashbook_entries e
                        LEFT JOIN cashflow_inbox i ON i.tenant_id=e.tenant_id AND i.event_id=e.event_id
                            AND i.branch_id=e.branch_id
                        WHERE e.tenant_id=? AND e.branch_id=? AND e.source_type='ORDER_PAYMENT' AND e.source_id=?
                        """,
                        (rs, n) -> rs.getBoolean(1),
                        posting.branchId(),
                        posting.shiftId(),
                        posting.fund(),
                        posting.amount(),
                        posting.payload(),
                        posting.tenantId(),
                        posting.branchId(),
                        posting.sourceId());
        return rows.isEmpty() ? new Replay(false, false) : new Replay(true, rows.getFirst());
    }

    public int insertInbox(Posting posting) {
        return jdbc.update(
                """
                INSERT INTO cashflow_inbox(event_id, tenant_id, branch_id, source_type, source_id, payload)
                VALUES (?, ?, ?, 'ORDER_PAYMENT', ?, ?::jsonb)
                ON CONFLICT DO NOTHING
                """,
                posting.eventId(),
                posting.tenantId(),
                posting.branchId(),
                posting.sourceId(),
                posting.payload());
    }

    public int insertCashbook(Posting posting) {
        return jdbc.update(
                """
                INSERT INTO cashbook_entries(tenant_id, branch_id, source_type, source_id, event_id, fund, direction, amount, shift_id)
                VALUES (?, ?, 'ORDER_PAYMENT', ?, ?, ?, 'IN', ?, ?)
                ON CONFLICT DO NOTHING
                """,
                posting.tenantId(),
                posting.branchId(),
                posting.sourceId(),
                posting.eventId(),
                posting.fund(),
                posting.amount(),
                posting.shiftId());
    }

    public void prepareRefund(Posting posting) {
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select rolsuper or rolbypassrls from pg_roles where rolname=current_user",
                        Boolean.class))) {
            throw new IllegalStateException("Cashflow runtime cannot bypass RLS");
        }
        jdbc.queryForObject(
                "select set_config('app.tenant_id',?,true)",
                String.class,
                posting.tenantId().toString());
        jdbc.queryForObject(
                "select set_config('app.branch_id',?,true)",
                String.class,
                posting.branchId().toString());
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "cashflow-event:" + posting.eventId());
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "order-refund:" + posting.tenantId() + ":" + posting.sourceId());
    }

    public Replay refundEventReplay(Posting posting) {
        var rows =
                jdbc.query(
                        """
                        SELECT payload = ?::jsonb FROM cashflow_inbox
                        WHERE tenant_id=? AND branch_id=? AND event_id=? AND source_type='ORDER_REFUND'
                        """,
                        (rs, n) -> rs.getBoolean(1),
                        posting.payload(),
                        posting.tenantId(),
                        posting.branchId(),
                        posting.eventId());
        return rows.isEmpty() ? new Replay(false, false) : new Replay(true, rows.getFirst());
    }

    public Replay refundReplay(Posting posting) {
        var rows =
                jdbc.query(
                        """
                        SELECT e.branch_id=? AND e.shift_id=? AND e.fund=? AND e.direction='OUT' AND e.amount=?
                            AND i.source_type='ORDER_REFUND'
                            AND (i.payload - 'eventId') = (?::jsonb - 'eventId') AS matches
                        FROM cashbook_entries e
                        LEFT JOIN cashflow_inbox i ON i.tenant_id=e.tenant_id AND i.event_id=e.event_id
                            AND i.branch_id=e.branch_id
                        WHERE e.tenant_id=? AND e.branch_id=? AND e.source_type='ORDER_REFUND' AND e.source_id=?
                        """,
                        (rs, n) -> rs.getBoolean(1),
                        posting.branchId(),
                        posting.shiftId(),
                        posting.fund(),
                        posting.amount(),
                        posting.payload(),
                        posting.tenantId(),
                        posting.branchId(),
                        posting.sourceId());
        return rows.isEmpty() ? new Replay(false, false) : new Replay(true, rows.getFirst());
    }

    public int insertRefundInbox(Posting posting) {
        return jdbc.update(
                """
                INSERT INTO cashflow_inbox(event_id, tenant_id, branch_id, source_type, source_id, payload)
                VALUES (?, ?, ?, 'ORDER_REFUND', ?, ?::jsonb)
                ON CONFLICT DO NOTHING
                """,
                posting.eventId(),
                posting.tenantId(),
                posting.branchId(),
                posting.sourceId(),
                posting.payload());
    }

    public int insertRefundCashbook(Posting posting) {
        return jdbc.update(
                """
                INSERT INTO cashbook_entries(tenant_id, branch_id, source_type, source_id, event_id, fund, direction, amount, shift_id)
                VALUES (?, ?, 'ORDER_REFUND', ?, ?, ?, 'OUT', ?, ?)
                ON CONFLICT DO NOTHING
                """,
                posting.tenantId(),
                posting.branchId(),
                posting.sourceId(),
                posting.eventId(),
                posting.fund(),
                posting.amount(),
                posting.shiftId());
    }
}
