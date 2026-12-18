package com.bf.order.service.impl;

import com.bf.common.dto.request.VietQrGenerationRequest;
import com.bf.common.dto.request.VietQrLookupRequest;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrTransferOutcome;
import com.bf.common.payment.VietQrReference;
import com.bf.order.api.OrderApi.PaymentInput;
import com.bf.order.client.VietQrMerchantClient;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.dto.response.VietQrReceiptResponse;
import com.bf.order.dto.response.VietQrSessionResponse;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.BillAllocation;
import com.bf.order.persistence.OrderRepository;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.repository.VietQrSessionRepository;
import com.bf.order.repository.VietQrSessionRepository.Session;
import com.bf.order.repository.VietQrSessionRepository.Transfer;
import com.bf.order.security.OrderScope;
import com.bf.order.service.OrderService;
import com.bf.order.service.VietQrPaymentService;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class VietQrPaymentServiceImpl implements VietQrPaymentService {
    private static final String PENDING = "PENDING";

    private static final String PAID = "PAID";

    private final OrderTransactionExecutor transactions;

    private final OrderRepository orders;

    private final VietQrSessionRepository sessions;

    private final VietQrMerchantClient merchant;

    private final OrderDependencies dependencies;

    private final OrderService payments;

    @Override
    public VietQrSessionResponse create(UUID orderId, String key) {
        if (key == null || key.isBlank() || key.length() > 128) {
            throw new OrderFailure(400, "INVALID_IDEMPOTENCY_KEY");
        }
        OrderScope scope = OrderScopeContext.require();
        return transactions.write(
                sql -> {
                    var current = orders.load(sql, orderId, true);
                    if (current.order().orderType() == Order.Type.TAKEAWAY
                            && scope.role() != OrderScope.Role.CASHIER) {
                        throw new OrderFailure(403, "FORBIDDEN");
                    }
                    var active = dependencies.verifyShift(current.order().shiftId());
                    active.require(scope.tenantId(), scope.branchId());
                    if (!active.shiftId().equals(current.order().shiftId())
                            || (active.deviceId() != null
                                    && (!"ACTIVE".equals(active.deviceStatus())
                                            || !active.deviceId()
                                                    .equals(dependencies.currentPos())))) {
                        throw new OrderFailure(403, "ORIGINAL_COUNTER_REQUIRED");
                    }
                    var previous = sessions.requested(sql, orderId, key);
                    if (previous.isPresent()) {
                        return response(
                                previous.get(), visibleStatus(previous.get(), current.version()));
                    }
                    long amount = remaining(current.order());
                    BillAllocation.lastBill(BillAllocation.read(sql, current));
                    var existing = sessions.active(sql, orderId).orElse(null);
                    Instant now = Instant.now();
                    if (existing != null) {
                        String state = effectiveStatus(existing, now);
                        if (PENDING.equals(state) && existing.version() == current.version()) {
                            sessions.remember(sql, orderId, key, existing.reference());
                            return response(existing, state);
                        }
                        sessions.status(
                                sql,
                                existing.reference(),
                                PENDING.equals(state) ? "CANCELED" : state);
                    }
                    String requestedReference = VietQrReference.newPayment();
                    var qr =
                            merchant.generate(
                                    scope.tenantBranch(),
                                    new VietQrGenerationRequest(requestedReference, amount));
                    String reference = qr.reference() == null ? requestedReference : qr.reference();
                    Instant created = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                    var session =
                            new Session(
                                    orderId,
                                    current.version(),
                                    reference,
                                    key,
                                    scope.userId(),
                                    scope.role(),
                                    amount,
                                    qr.bankAccount(),
                                    qr.callbackAccount(),
                                    qr.qrCode(),
                                    created,
                                    created.plusSeconds(600),
                                    PENDING);
                    sessions.insert(sql, session);
                    sessions.remember(sql, orderId, key, reference);
                    return response(session, PENDING);
                });
    }

    @Override
    public VietQrSessionResponse get(UUID orderId, String reference) {
        return transactions.read(sql -> {
            var session = findForOrder(sql, orderId, reference, false);
            var current = orders.load(sql, orderId, false);
            return response(session, visibleStatus(session, current.version()));
        });
    }

    @Override
    public VietQrSessionResponse cancel(UUID orderId, String reference) {
        return transactions.write(sql -> {
            orders.load(sql, orderId, true);
            var session = findForOrder(sql, orderId, reference, true);
            String status = effectiveStatus(session, Instant.now());
            if (PENDING.equals(status)) {
                sessions.status(sql, reference, "CANCELED");
                status = "CANCELED";
            }
            return response(session, status);
        });
    }

    @Override
    public List<VietQrReceiptResponse> receipts(UUID orderId, String reference) {
        return transactions.read(sql -> {
            findForOrder(sql, orderId, reference, false);
            return sessions.receipts(sql, reference);
        });
    }

    @Override
    public List<VietQrReceiptResponse> reconcile(UUID orderId, String reference, String reason) {
        var scope = OrderScopeContext.require();
        if (scope.role() != OrderScope.Role.OWNER && scope.role() != OrderScope.Role.MANAGER) {
            throw new OrderFailure(403, "VIETQR_REVIEW_FORBIDDEN");
        }
        if (reason == null || reason.isBlank() || reason.length() > 255) {
            throw new OrderFailure(400, "INVALID_VIETQR_REVIEW_REASON");
        }
        var session = transactions.read(sql -> findForOrder(sql, orderId, reference, false));
        var transfers = merchant.lookup(scope.tenantBranch(), new VietQrLookupRequest(reference, session.bankAccount()));
        // Multiple credits require manual financial reconciliation. Never auto-apply one and hide the others.
        String approval = transfers.size() == 1 ? reason : null;
        for (var transfer : transfers) {
            if (!reference.equals(transfer.reference())) {
                throw new OrderFailure(503, "VIETQR_LOOKUP_SCOPE_MISMATCH");
            }
            transactions.write(sql -> reconcile(sql, orderId, transfer, approval, transfers.size() > 1));
        }
        return receipts(orderId, reference);
    }

    @Override
    public VietQrTransferOutcome receive(VietQrTransfer transfer) {
        var branch = OrderScopeContext.requireTenantBranch();
        if (!"C".equals(transfer.transType())) {
            return new VietQrTransferOutcome(transfer.transactionId(), "IGNORED_DEBIT");
        }
        if (transfer.reference() == null) {
            return new VietQrTransferOutcome(transfer.transactionId(), "IGNORED_UNRELATED");
        }
        if (transfer.reference().matches("[VTWK][A-Z0-9]{12}")) {
            merchant.confirmVerification(branch, transfer);
            return new VietQrTransferOutcome(transfer.transactionId(), "VERIFIED");
        }
        if (!transfer.reference().matches("[PSUJ][A-Z0-9]{12}")) {
            return new VietQrTransferOutcome(transfer.transactionId(), "IGNORED_UNRELATED");
        }
        var session = transactions.read(sql -> sessions.byReference(sql, transfer.reference(), false).orElse(null));
        if (session == null) {
            throw new OrderFailure(404, "VIETQR_SESSION_NOT_FOUND");
        }
        var actor = new OrderScope(branch.tenantId(), branch.branchId(), session.actorId(), session.actorRole());
        return OrderScopeContext.call(actor,
                () -> transactions.write(sql -> reconcile(sql, session.orderId(), transfer, null, false)));
    }

    private VietQrTransferOutcome reconcile(JdbcOperations sql, UUID orderId, VietQrTransfer transfer,
            String reviewReason, boolean multipleCredits) {
        var current = orders.load(sql, orderId, true);
        var session = findForOrder(sql, orderId, transfer.reference(), true);
        Instant occurred = Instant.ofEpochMilli(transfer.transactionTime());
        String status = multipleCredits ? "REVIEW_MULTIPLE_CREDITS"
                : decision(session, current, transfer, occurred, Instant.now(), reviewReason != null);
        var record = new Transfer(transfer.reference(), transfer.account(), transfer.amount(), occurred, status);
        if (!sessions.insertTransfer(sql, transfer.bankReference(), record)) {
            var previous = sessions.transfer(sql, transfer.bankReference());
            if (!record.reference().equals(previous.reference()) || !matchesAccount(session, previous.account())
                    || !matchesAccount(session, record.account()) || record.amount() != previous.amount()
                    || !record.occurredAt().truncatedTo(ChronoUnit.SECONDS)
                            .equals(previous.occurredAt().truncatedTo(ChronoUnit.SECONDS))) {
                if (sameTransfer(record, previous)) {
                    return new VietQrTransferOutcome(transfer.transactionId(), previous.status());
                }
                throw OrderFailure.conflict("VIETQR_TRANSACTION_CONFLICT");
            }
            if (reviewReason == null || !PAID.equals(status) || PAID.equals(previous.status())) {
                return new VietQrTransferOutcome(transfer.transactionId(), previous.status());
            }
        }
        if (PAID.equals(status)) {
            // Use the same payment transaction and Cashflow workflow as the cashier API.
            String key =
                    "vietqr-"
                            + UUID.nameUUIDFromBytes(
                                    (orderId + ":" + transfer.bankReference())
                                            .getBytes(StandardCharsets.UTF_8));
            var branch = OrderScopeContext.requireTenantBranch();
            var originator =
                    new OrderScope(
                            branch.tenantId(),
                            branch.branchId(),
                            session.actorId(),
                            session.actorRole());
            var shift = dependencies.verifyShift(current.order().shiftId());
            boolean substitute = shift.deviceId() != null && "REVOKED".equals(shift.deviceStatus());
            if (substitute && reviewReason == null) {
                throw OrderFailure.conflict("COUNTER_CHANGED");
            }
            var payer = substitute ? OrderScopeContext.require() : originator;
            OrderScopeContext.call(
                    payer,
                    () ->
                            payments.applyBankTransfer(
                                    orderId,
                                    current.version(),
                                    key,
                                    new PaymentInput(
                                            "VIETQR",
                                            BigDecimal.valueOf(transfer.amount()),
                                            transfer.bankReference(),
                                            substitute ? reviewReason : null)));
            sessions.status(sql, transfer.reference(), PAID);
            if (reviewReason != null) {
                sessions.recordReview(sql, transfer.bankReference(), PAID, reviewReason);
            }
        } else if (PENDING.equals(session.status())) {
            sessions.status(sql, transfer.reference(), "REVIEW");
        }
        return new VietQrTransferOutcome(transfer.transactionId(), status);
    }

    private String decision(Session session, OrderRepository.Stored order, VietQrTransfer transfer,
            Instant occurred, Instant now, boolean reviewed) {
        if (!PENDING.equals(session.status())
                && !(reviewed && ("REVIEW".equals(session.status()) || "EXPIRED".equals(session.status())))) {
            return "REVIEW_SESSION_CLOSED";
        }
        if ((!reviewed && !now.isBefore(session.expiresAt())) || !occurred.isBefore(session.expiresAt())
                || occurred.isBefore(session.createdAt().truncatedTo(ChronoUnit.SECONDS))
                || occurred.isAfter(now.plusSeconds(30))) {
            return "REVIEW_TRANSFER_TIME";
        }
        if (!matchesAccount(session, transfer.account())) {
            return "REVIEW_ACCOUNT";
        }
        if (transfer.amount() != session.amount()) {
            return transfer.amount() < session.amount() ? "REVIEW_UNDERPAID" : "REVIEW_OVERPAID";
        }
        if (order.version() != session.version()
                || !canPay(order.order())
                || order.order()
                                .finalPayable()
                                .subtract(order.order().paidTotal())
                                .compareTo(BigDecimal.valueOf(transfer.amount()))
                        != 0) {
            return "REVIEW_ORDER_CHANGED";
        }
        var scope = OrderScopeContext.requireTenantBranch();
        var shift = dependencies.verifyShift(order.order().shiftId());
        if (!shift.shiftId().equals(order.order().shiftId())
                || !scope.tenantId().equals(shift.tenantId())
                || !scope.branchId().equals(shift.branchId())) {
            throw new OrderFailure(503, "INVALID_SHIFT_AUTHORITY");
        }
        if (!"OPEN".equals(shift.status())) {
            return "REVIEW_SHIFT_CLOSED";
        }
        if (shift.deviceId() != null && !"ACTIVE".equals(shift.deviceStatus())) {
            if (!"REVOKED".equals(shift.deviceStatus()) || !reviewed) {
                return "REVIEW_COUNTER_REVOKED";
            }
        }
        return PAID;
    }

    private static boolean matchesAccount(Session session, String account) {
        return account.equals(session.bankAccount()) || account.equals(session.callbackAccount());
    }

    private static boolean sameTransfer(Transfer first, Transfer second) {
        return first.reference().equals(second.reference()) && first.account().equals(second.account())
                && first.amount() == second.amount() && first.occurredAt().equals(second.occurredAt());
    }

    private Session findForOrder(JdbcOperations sql, UUID orderId, String reference, boolean lock) {
        return sessions.byReference(sql, reference, lock)
                .filter(session -> session.orderId().equals(orderId))
                .orElseThrow(() -> new OrderFailure(404, "VIETQR_SESSION_NOT_FOUND"));
    }

    private static boolean canPay(Order order) {
        return (order.status() == Order.Status.DRAFT || order.status() == Order.Status.PENDING)
                && !order.items().isEmpty();
    }

    private static long remaining(Order order) {
        if (!canPay(order)) {
            throw OrderFailure.conflict("VIETQR_ORDER_NOT_PAYABLE");
        }
        try {
            long outstanding = order.finalPayable().subtract(order.paidTotal()).longValueExact();
            if (outstanding > 0) {
                return outstanding;
            }
        } catch (ArithmeticException invalidVndAmount) {
            throw OrderFailure.conflict("VIETQR_REQUIRES_WHOLE_VND");
        }
        throw OrderFailure.conflict("VIETQR_ORDER_NOT_PAYABLE");
    }

    private static String effectiveStatus(Session session, Instant now) {
        return PENDING.equals(session.status()) && !now.isBefore(session.expiresAt())
                ? "EXPIRED"
                : session.status();
    }

    private static String visibleStatus(Session session, int version) {
        String state = effectiveStatus(session, Instant.now());
        return PENDING.equals(state) && version != session.version() ? "CANCELED" : state;
    }

    private static VietQrSessionResponse response(Session session, String status) {
        return new VietQrSessionResponse(session.orderId(), session.reference(), session.amount(), status,
                session.expiresAt(), PENDING.equals(status) ? session.qrCode() : null);
    }
}
