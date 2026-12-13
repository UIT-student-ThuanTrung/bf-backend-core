package com.bf.cashflow;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/** Receipt persistence facts; the application service owns the transaction and replay decisions. */
@Repository
public class ReceiptExpenseStore {
    public record ReceiptPostingRow(UUID branchId, String fund, BigDecimal amount) {}

    private final JdbcTemplate jdbc;

    public ReceiptExpenseStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void requireNonBypassRuntime() {
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select rolsuper or rolbypassrls from pg_roles where rolname=current_user",
                        Boolean.class))) {
            throw new IllegalStateException("Cashflow runtime cannot bypass RLS");
        }
    }

    public void prepareScope(UUID tenantId, UUID branchId) {
        jdbc.queryForObject(
                "select set_config('app.tenant_id',?,true)", String.class, tenantId.toString());
        jdbc.queryForObject(
                "select set_config('app.branch_id',?,true)", String.class, branchId.toString());
    }

    public void lockReceipt(UUID tenantId, UUID receiptId) {
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                tenantId + ":" + receiptId);
    }

    public Optional<ReceiptPostingRow> findPosting(UUID tenantId, UUID receiptId) {
        var rows =
                jdbc.query(
                        "select branch_id,fund,amount from cashbook_entries where tenant_id=? and"
                            + " source_type='RECEIPT_PAYMENT' and source_id=? and shift_id is null",
                        (rs, n) ->
                                new ReceiptPostingRow(
                                        rs.getObject(1, UUID.class),
                                        rs.getString(2),
                                        rs.getBigDecimal(3)),
                        tenantId,
                        receiptId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    Optional<Boolean> drawerReplay(ReceiptExpenseService.DrawerExpense event) {
        return jdbc
                .query(
                        """
                        SELECT shift_id,event_id,amount,fund FROM cashbook_entries
                        WHERE tenant_id=? AND branch_id=? AND source_type='RECEIPT_PAYMENT' AND source_id=?
                        """,
                        (rs, n) ->
                                event.shiftId().equals(rs.getObject(1, UUID.class))
                                        && event.eventId().equals(rs.getObject(2, UUID.class))
                                        && event.amount().compareTo(rs.getBigDecimal(3)) == 0
                                        && "CASH".equals(rs.getString(4)),
                        event.tenantId(),
                        event.branchId(),
                        event.receiptId())
                .stream()
                .findFirst();
    }

    boolean lockOpenDrawer(ReceiptExpenseService.DrawerExpense event) {
        return !jdbc.query(
                        """
                        SELECT shift_id FROM cash_shifts WHERE tenant_id=? AND branch_id=?
                        AND shift_id=? AND status='OPEN' FOR UPDATE
                        """,
                        (rs, n) -> rs.getObject(1, UUID.class),
                        event.tenantId(),
                        event.branchId(),
                        event.shiftId())
                .isEmpty();
    }

    void insertDrawerExpense(ReceiptExpenseService.DrawerExpense event) {
        jdbc.update(
                """
                INSERT INTO cashbook_entries(tenant_id,branch_id,source_type,source_id,event_id,fund,amount,shift_id)
                VALUES (?,?,'RECEIPT_PAYMENT',?,?,'CASH',?,?)
                """,
                event.tenantId(),
                event.branchId(),
                event.receiptId(),
                event.eventId(),
                event.amount(),
                event.shiftId());
    }

    public void insertExpense(
            UUID tenantId,
            UUID branchId,
            UUID receiptId,
            UUID eventId,
            String fund,
            BigDecimal amount) {
        jdbc.update(
                "insert into"
                    + " cashbook_entries(tenant_id,branch_id,source_type,source_id,event_id,fund,amount)"
                    + " values (?,?,'RECEIPT_PAYMENT',?,?,?,?)",
                tenantId,
                branchId,
                receiptId,
                eventId,
                fund,
                amount);
    }
}
