package com.bf.cashflow;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class CashShiftService {

    public record ShiftView(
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
    private final OrderPaymentStore payments;

    public CashShiftService(JdbcTemplate jdbc, OrderPaymentStore payments) {
        this.jdbc = jdbc;
        this.payments = payments;
    }

    private void applyScope(UUID tenantId, UUID branchId) {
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

    @Transactional
    public ShiftView openShift(
            UUID tenantId, UUID branchId, UUID userId, BigDecimal initialBalance) {
        applyScope(tenantId, branchId);
        var existing = findCurrentOpenShift(tenantId, branchId);
        if (existing.isPresent()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "An open shift already exists for this branch");
        }
        UUID shiftId = UUID.randomUUID();
        BigDecimal balance = initialBalance != null ? initialBalance : BigDecimal.ZERO;
        jdbc.update(
                "INSERT INTO cash_shifts(shift_id, tenant_id, branch_id, opened_by,"
                        + " initial_balance, status) VALUES (?, ?, ?, ?, ?, 'OPEN')",
                shiftId,
                tenantId,
                branchId,
                userId,
                balance);
        return getShift(tenantId, branchId, shiftId);
    }

    @Transactional
    public ShiftView closeShift(
            UUID tenantId, UUID branchId, UUID shiftId, UUID userId, BigDecimal actualCashBalance) {
        applyScope(tenantId, branchId);
        var current = getShift(tenantId, branchId, shiftId);
        if (!"OPEN".equals(current.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Shift is not OPEN");
        }
        jdbc.update(
                "UPDATE cash_shifts SET status = 'CLOSED', closed_by = ?, closed_at ="
                    + " CURRENT_TIMESTAMP, actual_cash_balance = ? WHERE shift_id = ? AND tenant_id"
                    + " = ? AND branch_id = ?",
                userId,
                actualCashBalance,
                shiftId,
                tenantId,
                branchId);
        return getShift(tenantId, branchId, shiftId);
    }

    @Transactional(readOnly = true)
    public ShiftView getShift(UUID tenantId, UUID branchId, UUID shiftId) {
        applyScope(tenantId, branchId);
        var list =
                jdbc.query(
                        "SELECT shift_id, tenant_id, branch_id, status, opened_by, opened_at,"
                            + " closed_by, closed_at, initial_balance, actual_cash_balance FROM"
                            + " cash_shifts WHERE shift_id = ? AND tenant_id = ? AND branch_id = ?",
                        (rs, rowNum) ->
                                new ShiftView(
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
                                        rs.getBigDecimal("actual_cash_balance")),
                        shiftId,
                        tenantId,
                        branchId);
        if (list.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found");
        }
        return list.getFirst();
    }

    @Transactional(readOnly = true)
    public Optional<ShiftView> findCurrentOpenShift(UUID tenantId, UUID branchId) {
        applyScope(tenantId, branchId);
        var list =
                jdbc.query(
                        "SELECT shift_id, tenant_id, branch_id, status, opened_by, opened_at,"
                                + " closed_by, closed_at, initial_balance, actual_cash_balance FROM"
                                + " cash_shifts WHERE tenant_id = ? AND branch_id = ? AND status ="
                                + " 'OPEN'",
                        (rs, rowNum) ->
                                new ShiftView(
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
                                        rs.getBigDecimal("actual_cash_balance")),
                        tenantId,
                        branchId);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
    }

    @Transactional(readOnly = true)
    public ShiftView verifyShift(UUID tenantId, UUID branchId, UUID shiftId) {
        return getShift(tenantId, branchId, shiftId);
    }

    @Transactional
    public void recordOrderPayment(
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            UUID orderId,
            UUID paymentId,
            UUID eventId,
            String paymentMethod,
            BigDecimal amount,
            String rawPayload) {
        if (tenantId == null
                || branchId == null
                || shiftId == null
                || orderId == null
                || eventId == null
                || !Set.of("CASH", "VIETQR", "CARD", "OTHER")
                        .contains(paymentMethod == null ? "" : paymentMethod)
                || amount == null
                || amount.signum() <= 0
                || amount.stripTrailingZeros().scale() > 0
                || amount.compareTo(new BigDecimal("99999999999999")) > 0
                || rawPayload == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid order payment");
        }
        // A missing paymentId is supported only for the already-published single-payment payload.
        UUID sourceId = paymentId != null ? paymentId : orderId;
        String fund = "CASH".equals(paymentMethod) ? "CASH" : "BANK";
        var posting =
                new OrderPaymentStore.Posting(
                        tenantId, branchId, shiftId, sourceId, eventId, fund, amount, rawPayload);
        payments.prepare(posting);
        var priorEvent = payments.eventReplay(posting);
        if (priorEvent.present() && !priorEvent.matches()) {
            throw paymentConflict();
        }
        var priorPayment = payments.paymentReplay(posting);
        if (priorPayment.present() && !priorPayment.matches()) {
            throw paymentConflict();
        }
        // Do not silently repair an orphan inbox or reinterpret another payment's event.
        if (priorEvent.present() && !priorPayment.present()) {
            throw paymentConflict();
        }
        int received = payments.insertInbox(posting);
        // An invisible other-scope row or another source type is never a successful replay.
        if (received == 0 && !priorEvent.present()) {
            throw paymentConflict();
        }
        if (priorPayment.present()) {
            return;
        }
        if (payments.insertCashbook(posting) != 1) {
            // Rolls back the inbox too; never ACK an unposted receipt.
            throw paymentConflict();
        }
    }

    private static ResponseStatusException paymentConflict() {
        return new ResponseStatusException(
                HttpStatus.CONFLICT, "Order payment identity or payload conflicts");
    }
}
