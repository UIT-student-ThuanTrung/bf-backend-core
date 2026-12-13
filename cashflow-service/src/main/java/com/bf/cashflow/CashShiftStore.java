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
            BigDecimal actualCashBalance,
            UUID deviceId,
            String deviceStatus) {
        public ShiftRow(
                UUID shiftId,
                UUID tenantId,
                UUID branchId,
                String status,
                UUID openedBy,
                Instant openedAt,
                UUID closedBy,
                Instant closedAt,
                BigDecimal initialBalance,
                BigDecimal actualCashBalance) {
            this(
                    shiftId,
                    tenantId,
                    branchId,
                    status,
                    openedBy,
                    openedAt,
                    closedBy,
                    closedAt,
                    initialBalance,
                    actualCashBalance,
                    null,
                    null);
        }
    }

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
                            + " closed_by, closed_at, initial_balance, actual_cash_balance,"
                            + " device_id FROM cash_shifts WHERE shift_id = ? AND tenant_id = ? AND"
                            + " branch_id = ?",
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
                            + " closed_by, closed_at, initial_balance, actual_cash_balance,"
                            + " device_id FROM cash_shifts WHERE tenant_id = ? AND branch_id = ?"
                            + " AND status = 'OPEN' AND device_id IS NULL",
                        CashShiftStore::mapRow,
                        tenantId,
                        branchId);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
    }

    private void guardLegacyOpening(UUID tenant, UUID branch) {
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "shift-policy:" + tenant + ":" + branch);
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM cash_shifts WHERE tenant_id=? AND branch_id=?"
                                + " AND device_id IS NOT NULL AND status<>'LOCKED')",
                        Boolean.class,
                        tenant,
                        branch))) {
            throw new IllegalStateException("A managed counter is in use");
        }
    }

    public int insertOpen(
            UUID shiftId, UUID tenantId, UUID branchId, UUID userId, BigDecimal balance) {
        guardLegacyOpening(tenantId, branchId);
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
                    + " = ? AND branch_id = ? AND status = 'OPEN' AND device_id IS NULL",
                userId,
                actualCashBalance,
                shiftId,
                tenantId,
                branchId);
    }

    private boolean lockOpen(UUID tenant, UUID branch, UUID shift) {
        return !jdbc.query(
                "SELECT shift_id FROM cash_shifts WHERE tenant_id=? AND branch_id=?"
                        + " AND shift_id=? AND status='OPEN' FOR UPDATE",
                (rs, index) -> rs.getObject(1, UUID.class),
                tenant,
                branch,
                shift).isEmpty();
    }

    public record DrawerTotals(BigDecimal opening, BigDecimal income, BigDecimal expense) {}

    /**
     * UC-36. Lock the shift in the scoped transaction. Read committed movements
     * after acquiring it, never from a branch-wide balance or from pending outbox events.
     */
    Optional<DrawerTotals> lockedDrawerTotals(UUID tenant, UUID branch, UUID shift) {
        if (!lockOpen(tenant, branch, shift)) {
            return Optional.empty();
        }
        return jdbc
                .query(
                        """
                        SELECT s.initial_balance,
                               coalesce(sum(e.amount) FILTER (WHERE e.direction='IN'),0),
                               coalesce(sum(e.amount) FILTER (WHERE e.direction='OUT'),0)
                          FROM cash_shifts s
                          LEFT JOIN cashbook_entries e
                            ON e.tenant_id=s.tenant_id AND e.branch_id=s.branch_id
                           AND e.shift_id=s.shift_id AND e.fund='CASH'
                         WHERE s.tenant_id=? AND s.branch_id=? AND s.shift_id=? AND s.status='OPEN'
                         GROUP BY s.shift_id,s.initial_balance
                        """,
                        (rs, index) ->
                                new DrawerTotals(
                                        rs.getBigDecimal(1),
                                        rs.getBigDecimal(2),
                                        rs.getBigDecimal(3)),
                        tenant,
                        branch,
                        shift)
                .stream()
                .findFirst();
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
                rs.getBigDecimal("actual_cash_balance"),
                rs.getObject("device_id", UUID.class),
                null);
    }
}
