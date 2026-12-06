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
                        "select branch_id,fund,amount from cashbook_entries where tenant_id=?"
                                + " and source_type='RECEIPT_PAYMENT' and source_id=?",
                        (rs, n) ->
                                new ReceiptPostingRow(
                                        rs.getObject(1, UUID.class),
                                        rs.getString(2),
                                        rs.getBigDecimal(3)),
                        tenantId,
                        receiptId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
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
