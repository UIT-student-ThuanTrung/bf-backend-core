package com.bf.cashflow;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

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
            BigDecimal actualCashBalance,
            UUID deviceId,
            String deviceStatus) {
        public ShiftView(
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

    private final CashShiftStore shifts;
    private final OrderPaymentStore payments;

    public CashShiftService(CashShiftStore shifts, OrderPaymentStore payments) {
        this.shifts = shifts;
        this.payments = payments;
    }

    @Transactional
    public ShiftView openShift(
            UUID tenantId, UUID branchId, UUID userId, BigDecimal initialBalance) {
        shifts.prepareScope(tenantId, branchId);
        var existing = findCurrentOpenShift(tenantId, branchId);
        if (existing.isPresent()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "An open shift already exists for this branch");
        }
        UUID shiftId = UUID.randomUUID();
        BigDecimal balance = initialBalance != null ? initialBalance : BigDecimal.ZERO;
        shifts.insertOpen(shiftId, tenantId, branchId, userId, balance);
        return getShift(tenantId, branchId, shiftId);
    }

    @Transactional
    public ShiftView closeShift(
            UUID tenantId, UUID branchId, UUID shiftId, UUID userId, BigDecimal actualCashBalance) {
        shifts.prepareScope(tenantId, branchId);
        var current = getShift(tenantId, branchId, shiftId);
        if (!"OPEN".equals(current.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Shift is not OPEN");
        }
        if (shifts.close(tenantId, branchId, shiftId, userId, actualCashBalance) != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Shift is not OPEN");
        }
        return getShift(tenantId, branchId, shiftId);
    }

    @Transactional(readOnly = true)
    public ShiftView getShift(UUID tenantId, UUID branchId, UUID shiftId) {
        shifts.prepareScope(tenantId, branchId);
        return shifts.findById(tenantId, branchId, shiftId)
                .map(CashShiftService::view)
                .orElseThrow(
                        () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
    }

    @Transactional(readOnly = true)
    public Optional<ShiftView> findCurrentOpenShift(UUID tenantId, UUID branchId) {
        shifts.prepareScope(tenantId, branchId);
        return shifts.findCurrentOpen(tenantId, branchId).map(CashShiftService::view);
    }

    /** Internal close input only. Never return expected amounts to a blind count client. */
    @Transactional(propagation = Propagation.MANDATORY)
    public CashShiftStore.DrawerTotals lockedTotals(UUID tenantId, UUID branchId, UUID shiftId) {
        shifts.prepareScope(tenantId, branchId);
        return shifts.lockedDrawerTotals(tenantId, branchId, shiftId)
                .orElseThrow(
                        () ->
                                new ResponseStatusException(
                                        HttpStatus.CONFLICT, "Shift is not OPEN"));
    }

    private static ShiftView view(CashShiftStore.ShiftRow row) {
        return new ShiftView(
                row.shiftId(),
                row.tenantId(),
                row.branchId(),
                row.status(),
                row.openedBy(),
                row.openedAt(),
                row.closedBy(),
                row.closedAt(),
                row.initialBalance(),
                row.actualCashBalance(),
                row.deviceId(),
                null);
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
        validateOrderMovement(
                tenantId, branchId, shiftId, orderId, eventId, paymentMethod, amount, rawPayload,
                "Invalid order payment");
        // A missing paymentId is supported only for the already-published single-payment payload.
        UUID sourceId = paymentId != null ? paymentId : orderId;
        var posting = buildPosting(
                tenantId, branchId, shiftId, sourceId, eventId, paymentMethod, amount, rawPayload);
        postOrderMovement(
                () -> payments.prepare(posting),
                () -> payments.eventReplay(posting),
                () -> payments.paymentReplay(posting),
                () -> payments.insertInbox(posting),
                () -> payments.insertCashbook(posting));
    }

    @Transactional
    public void recordOrderRefund(
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            UUID orderId,
            UUID refundId,
            UUID eventId,
            String paymentMethod,
            BigDecimal amount,
            String rawPayload) {
        if (refundId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid order refund");
        }
        validateOrderMovement(
                tenantId, branchId, shiftId, orderId, eventId, paymentMethod, amount, rawPayload,
                "Invalid order refund");
        var posting = buildPosting(
                tenantId, branchId, shiftId, refundId, eventId, paymentMethod, amount, rawPayload);
        postOrderMovement(
                () -> payments.prepareRefund(posting),
                () -> payments.refundEventReplay(posting),
                () -> payments.refundReplay(posting),
                () -> payments.insertRefundInbox(posting),
                () -> payments.insertRefundCashbook(posting));
    }

    private void validateOrderMovement(
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            UUID orderId,
            UUID eventId,
            String paymentMethod,
            BigDecimal amount,
            String rawPayload,
            String errorMessage) {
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
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, errorMessage);
        }
    }

    private OrderPaymentStore.Posting buildPosting(
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            UUID sourceId,
            UUID eventId,
            String paymentMethod,
            BigDecimal amount,
            String rawPayload) {
        String fund = "CASH".equals(paymentMethod) ? "CASH" : "BANK";
        return new OrderPaymentStore.Posting(
                tenantId, branchId, shiftId, sourceId, eventId, fund, amount, rawPayload);
    }

    private void postOrderMovement(
            Runnable prepare,
            Supplier<OrderPaymentStore.Replay> eventReplay,
            Supplier<OrderPaymentStore.Replay> entryReplay,
            IntSupplier insertInbox,
            IntSupplier insertCashbook) {
        prepare.run();
        var priorEvent = eventReplay.get();
        if (priorEvent.present() && !priorEvent.matches()) {
            throw paymentConflict();
        }
        var priorEntry = entryReplay.get();
        if (priorEntry.present() && !priorEntry.matches()) {
            throw paymentConflict();
        }
        // Do not silently repair an orphan inbox or reinterpret another payment's event.
        if (priorEvent.present() && !priorEntry.present()) {
            throw paymentConflict();
        }
        int received = insertInbox.getAsInt();
        // An invisible other-scope row or another source type is never a successful replay.
        if (received == 0 && !priorEvent.present()) {
            throw paymentConflict();
        }
        if (priorEntry.present()) {
            return;
        }
        if (insertCashbook.getAsInt() != 1) {
            // Rolls back the inbox too; never ACK an unposted receipt.
            throw paymentConflict();
        }
    }

    private static ResponseStatusException paymentConflict() {
        return new ResponseStatusException(
                HttpStatus.CONFLICT, "Order payment identity or payload conflicts");
    }
}
