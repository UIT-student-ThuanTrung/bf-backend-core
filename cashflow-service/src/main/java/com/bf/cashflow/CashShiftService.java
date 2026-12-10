package com.bf.cashflow;

import org.springframework.http.HttpStatus;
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
                row.actualCashBalance());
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
        if (tenantId == null
                || branchId == null
                || shiftId == null
                || orderId == null
                || refundId == null
                || eventId == null
                || !Set.of("CASH", "VIETQR", "CARD", "OTHER")
                        .contains(paymentMethod == null ? "" : paymentMethod)
                || amount == null
                || amount.signum() <= 0
                || amount.stripTrailingZeros().scale() > 0
                || amount.compareTo(new BigDecimal("99999999999999")) > 0
                || rawPayload == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid order refund");
        }
        String fund = "CASH".equals(paymentMethod) ? "CASH" : "BANK";
        var posting =
                new OrderPaymentStore.Posting(
                        tenantId, branchId, shiftId, refundId, eventId, fund, amount, rawPayload);
        payments.prepareRefund(posting);
        var priorEvent = payments.refundEventReplay(posting);
        if (priorEvent.present() && !priorEvent.matches()) {
            throw paymentConflict();
        }
        var priorRefund = payments.refundReplay(posting);
        if (priorRefund.present() && !priorRefund.matches()) {
            throw paymentConflict();
        }
        if (priorEvent.present() && !priorRefund.present()) {
            throw paymentConflict();
        }
        int received = payments.insertRefundInbox(posting);
        if (received == 0 && !priorEvent.present()) {
            throw paymentConflict();
        }
        if (priorRefund.present()) {
            return;
        }
        if (payments.insertRefundCashbook(posting) != 1) {
            throw paymentConflict();
        }
    }

    private static ResponseStatusException paymentConflict() {
        return new ResponseStatusException(
                HttpStatus.CONFLICT, "Order payment identity or payload conflicts");
    }
}
