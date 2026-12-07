package com.bf.cashflow;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Shift persistence facts; CashShiftService owns the transaction and lifecycle decisions. */
@Repository
public class CashShiftStore {
    public record ShiftRow(
            UUID shiftId,
            UUID tenantId,
            UUID branchId,
            String status,
            UUID openedBy,
            Instant openedAt,
            UUID closedBy,
            Instant closedAt,
            BigDecimal initialBalance,
            BigDecimal actualCashBalance) {}

    private final JdbcTemplate jdbc;

    public CashShiftStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void prepareScope(UUID tenantId, UUID branchId) {
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select rolsuper or rolbypassrls from pg_roles where rolname=current_user",
                        Boolean.class))) {
            throw new IllegalStateException("Cashflow runtime cannot bypass RLS");
        }
        jdbc.queryForObject(
                "select set_config('app.tenant_id',?,true)", String.class, tenantId.toString());
        jdbc.queryForObject(
                "select set_config('app.branch_id',?,true)", String.class, branchId.toString());
    }

    public Optional<ShiftRow> findById(UUID tenantId, UUID branchId, UUID shiftId) {
        var list =
                jdbc.query(
                        "SELECT shift_id, tenant_id, branch_id, status, opened_by, opened_at,"
                            + " closed_by, closed_at, initial_balance, actual_cash_balance FROM"
                            + " cash_shifts WHERE shift_id = ? AND tenant_id = ? AND branch_id = ?",
                        CashShiftStore::mapRow,
                        shiftId,
                        tenantId,
                        branchId);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
    }

    public Optional<ShiftRow> findCurrentOpen(UUID tenantId, UUID branchId) {
        var list =
                jdbc.query(
                        "SELECT shift_id, tenant_id, branch_id, status, opened_by, opened_at,"
                                + " closed_by, closed_at, initial_balance, actual_cash_balance FROM"
                                + " cash_shifts WHERE tenant_id = ? AND branch_id = ? AND status ="
                                + " 'OPEN'",
                        CashShiftStore::mapRow,
                        tenantId,
                        branchId);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
    }

    public int insertOpen(
            UUID shiftId, UUID tenantId, UUID branchId, UUID userId, BigDecimal balance) {
        return jdbc.update(
                "INSERT INTO cash_shifts(shift_id, tenant_id, branch_id, opened_by,"
                        + " initial_balance, status) VALUES (?, ?, ?, ?, ?, 'OPEN')",
                shiftId,
                tenantId,
                branchId,
                userId,
                balance);
    }

    public int close(
            UUID tenantId, UUID branchId, UUID shiftId, UUID userId, BigDecimal actualCashBalance) {
        return jdbc.update(
                "UPDATE cash_shifts SET status = 'CLOSED', closed_by = ?, closed_at ="
                    + " CURRENT_TIMESTAMP, actual_cash_balance = ? WHERE shift_id = ? AND tenant_id"
                    + " = ? AND branch_id = ? AND status = 'OPEN'",
                userId,
                actualCashBalance,
                shiftId,
                tenantId,
                branchId);
    }

    private static ShiftRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new ShiftRow(
                rs.getObject("shift_id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("branch_id", UUID.class),
                rs.getString("status"),
                rs.getObject("opened_by", UUID.class),
                rs.getTimestamp("opened_at") != null
                        ? rs.getTimestamp("opened_at").toInstant()
                        : null,
                rs.getObject("closed_by", UUID.class),
                rs.getTimestamp("closed_at") != null
                        ? rs.getTimestamp("closed_at").toInstant()
                        : null,
                rs.getBigDecimal("initial_balance"),
                rs.getBigDecimal("actual_cash_balance"));
    }
}
