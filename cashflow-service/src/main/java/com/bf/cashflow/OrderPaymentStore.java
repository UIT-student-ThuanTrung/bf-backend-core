package com.bf.cashflow;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Persistence facts for Order income and refunds; the caller owns the posting transaction and decisions. */
@Repository
public class OrderPaymentStore {

    private static final String SOURCE_PAYMENT = "ORDER_PAYMENT";
    private static final String SOURCE_REFUND = "ORDER_REFUND";
    private static final String LOCK_PAYMENT = "order-payment:";
    private static final String LOCK_REFUND = "order-refund:";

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
        prepareEntry(posting, LOCK_PAYMENT);
    }

    public Replay eventReplay(Posting posting) {
        return eventReplayFor(posting, SOURCE_PAYMENT);
    }

    public Replay paymentReplay(Posting posting) {
        return entryReplayFor(posting, SOURCE_PAYMENT, "IN");
    }

    public int insertInbox(Posting posting) {
        return insertInboxFor(posting, SOURCE_PAYMENT);
    }

    public int insertCashbook(Posting posting) {
        return insertCashbookFor(posting, SOURCE_PAYMENT, "IN");
    }

    public void prepareRefund(Posting posting) {
        prepareEntry(posting, LOCK_REFUND);
    }

    public Replay refundEventReplay(Posting posting) {
        return eventReplayFor(posting, SOURCE_REFUND);
    }

    public Replay refundReplay(Posting posting) {
        return entryReplayFor(posting, SOURCE_REFUND, "OUT");
    }

    public int insertRefundInbox(Posting posting) {
        return insertInboxFor(posting, SOURCE_REFUND);
    }

    public int insertRefundCashbook(Posting posting) {
        return insertCashbookFor(posting, SOURCE_REFUND, "OUT");
    }

    private void prepareEntry(Posting posting, String lockPrefix) {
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
        // The legacy inbox event identity is global. Keep this lock before the scoped entry lock.
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "cashflow-event:" + posting.eventId());
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                lockPrefix + posting.tenantId() + ":" + posting.sourceId());
    }

    private Replay eventReplayFor(Posting posting, String sourceType) {
        var rows =
                jdbc.query(
                        """
                        SELECT payload = ?::jsonb FROM cashflow_inbox
                        WHERE tenant_id=? AND branch_id=? AND event_id=? AND source_type=?
                        """,
                        (rs, n) -> rs.getBoolean(1),
                        posting.payload(),
                        posting.tenantId(),
                        posting.branchId(),
                        posting.eventId(),
                        sourceType);
        return rows.isEmpty() ? new Replay(false, false) : new Replay(true, rows.getFirst());
    }

    private Replay entryReplayFor(Posting posting, String sourceType, String direction) {
        var rows =
                jdbc.query(
                        """
                        SELECT e.branch_id=? AND e.shift_id=? AND e.fund=? AND e.direction=? AND e.amount=?
                            AND i.source_type=?
                            AND (i.payload - 'eventId') = (?::jsonb - 'eventId') AS matches
                        FROM cashbook_entries e
                        LEFT JOIN cashflow_inbox i ON i.tenant_id=e.tenant_id AND i.event_id=e.event_id
                            AND i.branch_id=e.branch_id
                        WHERE e.tenant_id=? AND e.branch_id=? AND e.source_type=? AND e.source_id=?
                        """,
                        (rs, n) -> rs.getBoolean(1),
                        posting.branchId(),
                        posting.shiftId(),
                        posting.fund(),
                        direction,
                        posting.amount(),
                        sourceType,
                        posting.payload(),
                        posting.tenantId(),
                        posting.branchId(),
                        sourceType,
                        posting.sourceId());
        return rows.isEmpty() ? new Replay(false, false) : new Replay(true, rows.getFirst());
    }

    private int insertInboxFor(Posting posting, String sourceType) {
        return jdbc.update(
                """
                INSERT INTO cashflow_inbox(event_id, tenant_id, branch_id, source_type, source_id, payload)
                VALUES (?, ?, ?, ?, ?, ?::jsonb)
                ON CONFLICT DO NOTHING
                """,
                posting.eventId(),
                posting.tenantId(),
                posting.branchId(),
                sourceType,
                posting.sourceId(),
                posting.payload());
    }

    private int insertCashbookFor(Posting posting, String sourceType, String direction) {
        return jdbc.update(
                """
                INSERT INTO cashbook_entries(tenant_id, branch_id, source_type, source_id, event_id, fund, direction, amount, shift_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """,
                posting.tenantId(),
                posting.branchId(),
                sourceType,
                posting.sourceId(),
                posting.eventId(),
                posting.fund(),
                direction,
                posting.amount(),
                posting.shiftId());
    }
}
