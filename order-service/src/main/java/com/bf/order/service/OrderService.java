package com.bf.order.service;

import com.bf.order.api.OrderApi.ApplyDiscountInput;
import com.bf.order.api.OrderApi.ApplyServiceFeeInput;
import com.bf.order.api.OrderApi.CancelItemInput;
import com.bf.order.api.OrderApi.Create;
import com.bf.order.api.OrderApi.Delivery;
import com.bf.order.api.OrderApi.EqualBillRequest;
import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.api.OrderApi.MergeOrderInput;
import com.bf.order.api.OrderApi.MoveTableInput;
import com.bf.order.api.OrderApi.Operation;
import com.bf.order.api.OrderApi.PaymentInput;
import com.bf.order.api.OrderApi.Result;
import com.bf.order.api.OrderApi.Send;
import com.bf.order.api.OrderApi.SplitOrderInput;
import com.bf.order.api.OrderApi.TakeawayTicket;
import com.bf.order.api.OrderApi.View;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.EqualBills;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.RecipeReferenceSet;
import com.bf.order.domain.TakeawayPolicy;
import com.bf.order.dto.request.RefundOrderRequest;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.BillAllocation;
import com.bf.order.persistence.OrderRepository;
import com.bf.order.persistence.OrderRepository.Stored;
import com.bf.order.persistence.OrderShiftSeal;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.security.OrderScope;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
public class OrderService {
    private final OrderRepository repository;
    private final OrderTransactionExecutor transactions;
    private final OrderDependencies dependencies;
    private final OrderOutbox outbox;

    public OrderService(
            OrderRepository repository,
            OrderTransactionExecutor transactions,
            OrderDependencies dependencies) {
        this(repository, transactions, dependencies, null);
    }

    @Autowired
    public OrderService(
            OrderRepository repository,
            OrderTransactionExecutor transactions,
            OrderDependencies dependencies,
            @Autowired(required = false) OrderOutbox outbox) {
        this.repository = repository;
        this.transactions = transactions;
        this.dependencies = dependencies;
        this.outbox = outbox;
    }

    public List<TakeawayTicket> takeawayQueue() {
        var scope = OrderScopeContext.require();
        boolean cashier = scope.role() == OrderScope.Role.CASHIER;
        if (!cashier && scope.role() != OrderScope.Role.OWNER && scope.role() != OrderScope.Role.MANAGER) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
        UUID pos = dependencies.currentPos();
        if (pos == null) {
            throw new OrderFailure(403, "ACTIVE_POS_REQUIRED");
        }
        var shifts = new HashMap<UUID, Order.OpenShift>();
        var tickets = new ArrayList<TakeawayTicket>();
        for (var candidate : repository.takeawayQueue()) {
            if (!cashier && candidate.paid()) {
                continue;
            }
            var shift = shifts.computeIfAbsent(candidate.shiftId(), dependencies::verifyShift);
            if (!candidate.shiftId().equals(shift.shiftId())
                    || !scope.tenantId().equals(shift.tenantId())
                    || !scope.branchId().equals(shift.branchId())) {
                throw new OrderFailure(503, "INVALID_SHIFT_AUTHORITY");
            }
            if (!"OPEN".equals(shift.status()) || shift.deviceId() == null) {
                continue;
            }
            boolean original = pos.equals(shift.deviceId());
            if (cashier ? original && "ACTIVE".equals(shift.deviceStatus())
                    : !original && "REVOKED".equals(shift.deviceStatus())) {
                tickets.add(new TakeawayTicket(candidate.orderId(), candidate.queueNo()));
            }
        }
        return tickets;
    }

    public View get(UUID id) {
        return View.of(repository.get(id));
    }

    public Result create(String key, Create input) {
        if (input.effectiveType() == Order.Type.TAKEAWAY) {
            requireTakeawayActor();
        }
        return concurrentReplay(key, hash("CREATE", input), () -> createOnce(key, input));
    }

    private Result createOnce(String key, Create input) {
        String hash = hash("CREATE", input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var scope = OrderScopeContext.require();
        if (input.effectiveType() == Order.Type.TAKEAWAY) {
            requireTakeawayActor();
        }
        if (input.effectiveType() == Order.Type.DINE_IN && input.tableId() == null
                || input.effectiveType() == Order.Type.TAKEAWAY
                        && (input.tableId() != null || input.source() != Order.Source.POS)) {
            throw new OrderFailure(400, "INVALID_ORDER_TYPE_TABLE");
        }
        var shift = verifyOpenShift(input.shiftId(), scope.tenantId(), scope.branchId());
        if (shift.deviceId() != null
                && (!"ACTIVE".equals(shift.deviceStatus())
                        || (scope.role() != OrderScope.Role.WAITER
                                && !shift.deviceId().equals(dependencies.currentPos())))) {
            throw new OrderFailure(403, "ACTIVE_ORIGINAL_COUNTER_REQUIRED");
        }
        TakeawayPolicy policy;
        if (input.effectiveType() == Order.Type.DINE_IN) {
            dependencies.verifyTable(input.tableId());
            policy = null;
        } else {
            policy = dependencies.takeawayPolicy();
            policy.queueContext(scope.tenantId(), scope.branchId(), Instant.now());
        }
        var order =
                new Order(
                        input.orderId(),
                        scope.tenantId(),
                        scope.branchId(),
                        shift,
                        input.tableId(),
                        scope.userId(),
                        now(),
                        input.source(),
                        input.effectiveType());
        return transactions.write(
                sql -> {
                    lockKey(sql, key);
                    var repeated = replay(sql, key, hash);
                    if (repeated != null) {
                        return repeated;
                    }
                    var stored = repository.create(order, policy);
                    tableEvent(sql, stored, null);
                    return remember(sql, key, hash, new Result(View.of(stored), null));
                });
    }

    public Result add(UUID id, int version, String key, ItemInput input) {
        authorizeMutation(id);
        return concurrentReplay(
                key, hash("ADD:" + id, input), () -> addOnce(id, version, key, input));
    }

    private Result addOnce(UUID id, int version, String key, ItemInput input) {
        String hash = hash("ADD:" + id, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        // Validate financial mutability before making an external request.
        if (stored.order().status() != Order.Status.DRAFT
                && stored.order().status() != Order.Status.PENDING) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED");
        }
        if (stored.order().hasCompletedPayment()) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        }
        validateOptions(input);
        var quote = dependencies.quote(input);
        stored.order()
                .add(
                        new Order.Item(
                                UUID.randomUUID(),
                                quote,
                                input.quantity(),
                                input.note(),
                                Order.Progress.DRAFT,
                                OrderScopeContext.require().userId(),
                                now()));
        return commit(stored, version, key, hash, null);
    }

    public Result replace(UUID id, UUID itemId, int version, String key, ItemInput input) {
        authorizeMutation(id);
        return concurrentReplay(
                key,
                hash("REPLACE:" + id + ":" + itemId, input),
                () -> replaceOnce(id, itemId, version, key, input));
    }

    private Result replaceOnce(UUID id, UUID itemId, int version, String key, ItemInput input) {
        String hash = hash("REPLACE:" + id + ":" + itemId, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        validateOptions(input);
        var item =
                stored.order().items().stream()
                        .filter(i -> i.orderItemId().equals(itemId))
                        .findFirst()
                        .orElseThrow(() -> new OrderFailure(404, "RESOURCE_NOT_FOUND"));
        if (stored.order().status() != Order.Status.DRAFT
                && stored.order().status() != Order.Status.PENDING) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED");
        }
        if (stored.order().hasCompletedPayment()) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        }
        if (item.status() != Order.Progress.DRAFT) {
            throw OrderFailure.conflict("SENT_ITEM_IMMUTABLE");
        }
        stored.order()
                .replace(
                        new Order.Item(
                                itemId,
                                dependencies.quote(input),
                                input.quantity(),
                                input.note(),
                                Order.Progress.DRAFT,
                                item.createdBy(),
                                item.createdAt()));
        return commit(stored, version, key, hash, null);
    }

    public Result remove(UUID id, UUID itemId, int version, String key) {
        authorizeMutation(id);
        return concurrentReplay(
                key, hash("REMOVE:" + id, itemId), () -> removeOnce(id, itemId, version, key));
    }

    private Result removeOnce(UUID id, UUID itemId, int version, String key) {
        String hash = hash("REMOVE:" + id, itemId);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        stored.order().remove(itemId);
        return commit(stored, version, key, hash, null);
    }

    public Result discard(UUID id, int version, String key) {
        authorizeMutation(id);
        return concurrentReplay(key, hash("DISCARD", id), () -> discardOnce(id, version, key));
    }

    private Result discardOnce(UUID id, int version, String key) {
        String hash = hash("DISCARD", id);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        stored.order().discardDraft();
        return commit(stored, version, key, hash, null);
    }

    public Result send(UUID id, int version, String key, Send input) {
        authorizeMutation(id);
        return concurrentReplay(
                key, hash("SEND:" + id, input), () -> sendOnce(id, version, key, input));
    }

    private Result sendOnce(UUID id, int version, String key, Send input) {
        String hash = hash("SEND:" + id, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        if (new HashSet<>(input.orderItemIds()).size() != input.orderItemIds().size()) {
            throw new OrderFailure(400, "DUPLICATE_ORDER_ITEM");
        }
        var stored = prepare(id, version);
        verifyOpenShift(stored.order().shiftId(), stored.order().tenantId(), stored.order().branchId());
        var quotes = new HashMap<UUID, Order.Quote>();
        var references = new HashMap<UUID, RecipeReferenceSet>();
        var itemsForRouting = new ArrayList<Order.Item>();
        for (UUID itemId : input.orderItemIds()) {
            var item =
                    stored.order().items().stream()
                            .filter(i -> i.orderItemId().equals(itemId))
                            .findFirst()
                            .orElseThrow(() -> new OrderFailure(404, "RESOURCE_NOT_FOUND"));
            if (item.status() != Order.Progress.DRAFT) {
                throw OrderFailure.conflict("ITEM_ALREADY_SENT");
            }
            var quote =
                    dependencies.quote(
                            new ItemInput(
                                    item.quote().variantId(),
                                    item.quantity(),
                                    item.quote().options().stream()
                                            .map(Order.Option::optionItemId)
                                            .toList(),
                                    item.note()));
            quotes.put(itemId, quote);
            references.put(itemId, dependencies.references(item));
            itemsForRouting.add(
                    new Order.Item(
                            item.orderItemId(),
                            quote,
                            item.quantity(),
                            item.note(),
                            item.status(),
                            item.createdBy(),
                            item.createdAt()));
        }
        var resolvedPrepAreas = dependencies.resolvePrepAreas(itemsForRouting);
        var batch =
                stored.order()
                        .send(
                                UUID.randomUUID(),
                                new HashSet<>(input.orderItemIds()),
                                quotes,
                                references,
                                resolvedPrepAreas,
                                now());
        var result = commit(stored, version, key, hash, batch);
        triggerFastDispatch();
        return result;
    }

    public Result applyDiscounts(UUID id, int version, String key, ApplyDiscountInput input) {
        authorizeMutation(id);
        return concurrentReplay(
                key,
                hash("DISCOUNT:" + id, input),
                () -> applyDiscountsOnce(id, version, key, input));
    }

    private Result applyDiscountsOnce(UUID id, int version, String key, ApplyDiscountInput input) {
        String hash = hash("DISCOUNT:" + id, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        stored.order()
                .applyDiscounts(
                        input.orderDiscount(),
                        input.lineDiscounts(),
                        OrderScopeContext.require().userId(),
                        now());
        return commit(stored, version, key, hash, null);
    }

    public Result applyServiceFee(UUID id, int version, String key, ApplyServiceFeeInput input) {
        authorizeMutation(id);
        return concurrentReplay(
                key, hash("FEE:" + id, input), () -> applyServiceFeeOnce(id, version, key, input));
    }

    private Result applyServiceFeeOnce(
            UUID id, int version, String key, ApplyServiceFeeInput input) {
        String hash = hash("FEE:" + id, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        stored.order()
                .applyServiceFee(
                        input.mode(),
                        input.policyVersion(),
                        input.rate(),
                        input.basisLabel(),
                        now());
        return commit(stored, version, key, hash, null);
    }

    private void requireBillActor() {
        var role = OrderScopeContext.require().role();
        if (role != OrderScope.Role.CASHIER && role != OrderScope.Role.OWNER
                && role != OrderScope.Role.MANAGER) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
    }

    public BillAllocation.Breakdown bills(UUID id) {
        requireBillActor();
        return transactions.write(sql -> BillAllocation.read(sql, repository.load(sql, id, true)));
    }

    public Result confirmBills(UUID id, int version, String key, EqualBillRequest input) {
        requireBillActor();
        authorizeMutation(id);
        var scope = OrderScopeContext.require();
        String digest = hash("EQUAL_BILLS:" + id + ":" + scope.userId() + ":" + version, input);
        return concurrentReplay(key, digest, () -> {
            var prior = replay(key, digest);
            if (prior != null) {
                return prior;
            }
            var stored = prepare(id, version);
            var order = stored.order();
            if (order.orderType() != Order.Type.DINE_IN || order.items().isEmpty()
                    || (order.status() != Order.Status.DRAFT && order.status() != Order.Status.PENDING)
                    || order.hasCompletedPayment()) {
                throw OrderFailure.conflict("ORDER_NOT_SPLITTABLE");
            }
            var bills = new EqualBills(input.total(), input.people());
            if (order.finalPayable().compareTo(bills.total()) != 0) {
                throw OrderFailure.conflict("BILL_PREVIEW_CHANGED");
            }
            var shift = verifyOpenShift(order.shiftId(), order.tenantId(), order.branchId());
            if (shift.deviceId() != null && (!"ACTIVE".equals(shift.deviceStatus())
                    || !shift.deviceId().equals(dependencies.currentPos()))) {
                throw new OrderFailure(403, "ORIGINAL_POS_REQUIRED");
            }
            return transactions.write(sql -> {
                lockKey(sql, key);
                var repeated = replay(sql, key, digest);
                if (repeated != null) {
                    return repeated;
                }
                var saved = repository.save(sql, stored, version);
                BillAllocation.confirm(sql, order, bills.people());
                tableEvent(sql, saved, null);
                return remember(sql, key, digest, new Result(View.of(saved), null));
            });
        });
    }

    public Result pay(UUID id, int version, String key, PaymentInput input) {
        if ("VIETQR".equals(input.paymentMethod())) {
            throw new OrderFailure(400, "VIETQR_SESSION_REQUIRED");
        }
        return submitPayment(id, version, key, input, false);
    }

    /** Only reached from the validated bank transfer workflow, never from the POS pay endpoint. */
    public Result applyBankTransfer(UUID id, int version, String key, PaymentInput input) {
        if (!"VIETQR".equals(input.paymentMethod())) {
            throw new OrderFailure(400, "INVALID_PAYMENT_METHOD");
        }
        return submitPayment(id, version, key, input, true);
    }

    private Result submitPayment(
            UUID id, int version, String key, PaymentInput input, boolean bank) {
        var role = OrderScopeContext.require().role();
        if (role != OrderScope.Role.OWNER
                && role != OrderScope.Role.MANAGER
                && role != OrderScope.Role.CASHIER) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
        if (input.substituteReason() == null) {
            authorizeMutation(id);
        } else if (role == OrderScope.Role.CASHIER) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
        return concurrentReplay(
                key, hash("PAY:" + id, input), () -> payOnce(id, version, key, input, bank));
    }

    private Result payOnce(UUID id, int version, String key, PaymentInput input, boolean bank) {
        String hash = hash("PAY:" + id, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        // D08 substitutes are authorized against both counters below, before recording payment.
        var stored = input.substituteReason() == null
                ? prepare(id, version)
                : requireVersion(repository.get(id), version);
        var order = stored.order();
        var shift = verifyOpenShift(order.shiftId(), order.tenantId(), order.branchId());
        var role = OrderScopeContext.require().role();
        boolean manager = role == OrderScope.Role.OWNER || role == OrderScope.Role.MANAGER;
        if (!manager && role != OrderScope.Role.CASHIER) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
        boolean replacing = shift.deviceId() != null && "REVOKED".equals(shift.deviceStatus());

        UUID collecting = null;
        if (shift.deviceId() != null) {
            if (replacing) {
                if (!manager
                        || input.substituteReason() == null
                        || input.substituteReason().isBlank()
                        || input.substituteReason().length() > 255) {
                    throw new OrderFailure(403, "SUBSTITUTE_REASON_REQUIRED");
                }
                collecting = dependencies.currentPos();
                if (collecting == null || shift.deviceId().equals(collecting)) {
                    throw new OrderFailure(403, "ACTIVE_POS_REQUIRED");
                }
            } else {
                if (!"ACTIVE".equals(shift.deviceStatus())
                        || (!bank && !shift.deviceId().equals(dependencies.currentPos()))) {
                    throw new OrderFailure(403, "ORIGINAL_COUNTER_REQUIRED");
                }
                collecting = shift.deviceId();
            }
        }
        if (!replacing && input.substituteReason() != null) {
            throw new OrderFailure(400, "UNEXPECTED_SUBSTITUTE_REASON");
        }
        UUID pos = collecting;
        var checked = shift;
        UUID paymentId = UUID.randomUUID();
        var scope = OrderScopeContext.require();
        var payment =
                stored.order()
                        .recordPayment(
                                paymentId,
                                input.paymentMethod(),
                                input.amount(),
                                input.transactionReference(),
                                scope.userId(),
                                now());

        var result =
                transactions.write(
                        sql -> {
                            lockKey(sql, key);
                            var repeated = replay(sql, key, hash);
                            if (repeated != null) {
                                return repeated;
                            }
                            var saved = repository.save(sql, stored, version);
                            BillAllocation.assign(
                                    sql, saved, paymentId, payment.amount(),
                                    input.billNumber(), bank);
                            if (pos != null
                                    && sql.update(
                                                    """
                                                    UPDATE order_payments SET original_counter=?, collecting_counter=?, substitute_reason=?
                                                    WHERE tenant_id=? AND branch_id=? AND order_id=? AND payment_id=?
                                                    AND original_counter IS NULL
                                                    """,
                                                    checked.deviceId(),
                                                    pos,
                                                    input.substituteReason(),
                                                    scope.tenantId(),
                                                    scope.branchId(),
                                                    id,
                                                    paymentId)
                                            != 1) {
                                throw OrderFailure.conflict("PAYMENT_COUNTER_CONFLICT");
                            }
                            tableEvent(sql, saved, paymentId);

                            // Each committed payment is a cashbook source, including a partial
                            // settlement.
                            // Keep the legacy wire shape; PAID is not the delivery trigger.
                            UUID eventId = UUID.randomUUID();
                            var paidEvent =
                                    new OrderPaidEvent(
                                            eventId,
                                            scope.tenantId(),
                                            scope.branchId(),
                                            saved.order().shiftId(),
                                            saved.order().orderId(),
                                            payment.paymentId(),
                                            payment.paymentMethod(),
                                            payment.amount(),
                                            payment.paidAt());
                            enqueue(
                                    sql,
                                    saved.order().orderId(),
                                    paymentId,
                                    eventId,
                                    "CASHFLOW",
                                    paidEvent);

                            // QĐ-02: payment commits Cashflow only. It proves no kitchen progress.
                            return remember(sql, key, hash, new Result(View.of(saved), paymentId));
                        });
        triggerFastDispatch();
        return result;
    }

    public Result refund(UUID id, int version, String key, RefundOrderRequest input) {
        var scope = OrderScopeContext.require();
        if (scope.role() != OrderScope.Role.MANAGER && scope.role() != OrderScope.Role.OWNER) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
        return concurrentReplay(
                key, hash("REFUND:" + id, input), () -> refundOnce(id, version, key, input));
    }

    private Result refundOnce(UUID id, int version, String key, RefundOrderRequest input) {
        String hash = hash("REFUND:" + id, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        verifyOpenShift(stored.order().shiftId(), stored.order().tenantId(), stored.order().branchId());
        stored.order().refund(input.reason());

        var scope = OrderScopeContext.require();
        UUID refundOpId = UUID.randomUUID();
        Instant refundedAt = now();
        var result =
                transactions.write(
                        sql -> {
                            lockKey(sql, key);
                            var repeated = replay(sql, key, hash);
                            if (repeated != null) {
                                return repeated;
                            }
                            OrderShiftSeal.requireWritable(sql, stored.order().shiftId());
                            var saved = repository.save(sql, stored, version);
                            tableEvent(sql, saved, refundOpId);

                            for (var payment : saved.order().payments()) {
                                if (!"COMPLETED".equals(payment.status())) {
                                    continue;
                                }
                                UUID refundId = UUID.randomUUID();
                                sql.update(
                                        "INSERT INTO order_refunds"
                                            + " (refund_id,tenant_id,branch_id,order_id,shift_id,"
                                            + "payment_method,amount,reason,refunded_by,refunded_at)"
                                            + " VALUES(?,?,?,?,?,?,?,?,?,?)",
                                        refundId,
                                        scope.tenantId(),
                                        scope.branchId(),
                                        saved.order().orderId(),
                                        saved.order().shiftId(),
                                        payment.paymentMethod(),
                                        payment.amount(),
                                        input.reason(),
                                        scope.userId(),
                                        Timestamp.from(refundedAt));
                                UUID cfEventId = UUID.randomUUID();
                                var refundEvent =
                                        new OrderRefundEvent(
                                                "ORDER_REFUND",
                                                cfEventId,
                                                scope.tenantId(),
                                                scope.branchId(),
                                                saved.order().shiftId(),
                                                saved.order().orderId(),
                                                refundId,
                                                payment.paymentMethod(),
                                                payment.amount(),
                                                input.reason(),
                                                refundedAt);
                                enqueue(
                                        sql,
                                        saved.order().orderId(),
                                        refundOpId,
                                        cfEventId,
                                        "CASHFLOW",
                                        refundEvent);
                            }

                            for (var item : saved.order().items()) {
                                if (item.status() == Order.Progress.CANCELLED) {
                                    continue;
                                }
                                UUID invEventId = UUID.randomUUID();
                                var reverseEvent =
                                        new InventoryReverseEvent(
                                                "REVERSE_SALE",
                                                invEventId,
                                                invEventId,
                                                item.orderItemId(),
                                                input.reason());
                                enqueue(
                                        sql,
                                        saved.order().orderId(),
                                        refundOpId,
                                        invEventId,
                                        "INVENTORY",
                                        reverseEvent);
                            }
                            return remember(sql, key, hash, new Result(View.of(saved), refundOpId));
                        });
        triggerFastDispatch();
        return result;
    }

    public Result releaseTable(UUID id, int version, String key) {
        authorizeMutation(id);
        return concurrentReplay(
                key,
                hash("RELEASE_TABLE:" + id, version),
                () -> releaseTableOnce(id, version, key));
    }

    private Result releaseTableOnce(UUID id, int version, String key) {
        String hash = hash("RELEASE_TABLE:" + id, version);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        stored.order().releaseTable();
        return commit(stored, version, key, hash, null);
    }

    public Result cancelItem(UUID id, UUID itemId, int version, String key, CancelItemInput input) {
        authorizeMutation(id);
        return concurrentReplay(
                key,
                hash("CANCEL_ITEM:" + id + ":" + itemId, input),
                () -> cancelItemOnce(id, itemId, version, key, input));
    }

    private Result cancelItemOnce(
            UUID id, UUID itemId, int version, String key, CancelItemInput input) {
        String hash = hash("CANCEL_ITEM:" + id + ":" + itemId, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        var scope = OrderScopeContext.require();
        boolean isManager =
                scope.role() == OrderScope.Role.MANAGER || scope.role() == OrderScope.Role.OWNER;
        stored.order().cancelItem(itemId, input.reason(), scope.userId(), isManager);

        var result =
                transactions.write(
                        sql -> {
                            lockKey(sql, key);
                            var repeated = replay(sql, key, hash);
                            if (repeated != null) {
                                return repeated;
                            }
                            var saved = repository.save(sql, stored, version);

                            UUID eventId = UUID.randomUUID();
                            var cancelEvent =
                                    Map.of(
                                            "action",
                                            "ITEM_CANCELLED",
                                            "eventId",
                                            eventId,
                                            "orderId",
                                            saved.order().orderId(),
                                            "orderItemId",
                                            itemId,
                                            "reason",
                                            input.reason());
                            enqueue(
                                    sql,
                                    saved.order().orderId(),
                                    null,
                                    eventId,
                                    "KITCHEN",
                                    cancelEvent);
                            return remember(sql, key, hash, new Result(View.of(saved), null));
                        });
        triggerFastDispatch();
        return result;
    }

    public Result moveTable(UUID id, int version, String key, MoveTableInput input) {
        authorizeMutation(id);
        return concurrentReplay(
                key, hash("MOVE_TABLE:" + id, input), () -> moveTableOnce(id, version, key, input));
    }

    private Result moveTableOnce(UUID id, int version, String key, MoveTableInput input) {
        String hash = hash("MOVE_TABLE:" + id, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        UUID oldTableId = stored.order().tableId();
        dependencies.verifyTable(input.targetTableId());
        stored.order().moveTable(input.targetTableId());

        return transactions.write(
                sql -> {
                    lockKey(sql, key);
                    var repeated = replay(sql, key, hash);
                    if (repeated != null) {
                        return repeated;
                    }
                    var scope = OrderScopeContext.require();

                    long oldEpoch =
                            sql.queryForObject(
                                    "UPDATE order_table_epochs SET epoch=epoch+1 WHERE tenant_id=?"
                                            + " AND branch_id=? AND table_id=? RETURNING epoch",
                                    Long.class,
                                    scope.tenantId(),
                                    scope.branchId(),
                                    oldTableId);
                    UUID freeOldTableEvent = UUID.randomUUID();
                    enqueue(
                            sql,
                            stored.order().orderId(),
                            null,
                            freeOldTableEvent,
                            "TABLE",
                            new TableEvent(
                                    freeOldTableEvent,
                                    oldTableId,
                                    stored.order().orderId(),
                                    oldEpoch,
                                    version,
                                    "AVAILABLE",
                                    Instant.now()));

                    sql.update(
                            "INSERT INTO order_table_epochs(tenant_id,branch_id,table_id,epoch)"
                                    + " VALUES(?,?,?,0) ON CONFLICT DO NOTHING",
                            scope.tenantId(),
                            scope.branchId(),
                            input.targetTableId());
                    long newEpoch =
                            sql.queryForObject(
                                    "UPDATE order_table_epochs SET epoch=epoch+1 WHERE tenant_id=?"
                                            + " AND branch_id=? AND table_id=? RETURNING epoch",
                                    Long.class,
                                    scope.tenantId(),
                                    scope.branchId(),
                                    input.targetTableId());

                    sql.update(
                            "UPDATE orders SET table_id=?, claim_epoch=? WHERE tenant_id=? AND"
                                    + " branch_id=? AND order_id=?",
                            input.targetTableId(),
                            newEpoch,
                            scope.tenantId(),
                            scope.branchId(),
                            id);

                    var saved = repository.save(sql, stored, version);

                    UUID occupyNewTableEvent = UUID.randomUUID();
                    enqueue(
                            sql,
                            saved.order().orderId(),
                            null,
                            occupyNewTableEvent,
                            "TABLE",
                            new TableEvent(
                                    occupyNewTableEvent,
                                    input.targetTableId(),
                                    saved.order().orderId(),
                                    newEpoch,
                                    saved.version(),
                                    "OCCUPIED",
                                    Instant.now()));

                    UUID kitchenEventId = UUID.randomUUID();
                    var moveEvent =
                            Map.of(
                                    "action",
                                    "TABLE_MOVED",
                                    "eventId",
                                    kitchenEventId,
                                    "orderId",
                                    saved.order().orderId(),
                                    "oldTableId",
                                    oldTableId,
                                    "newTableId",
                                    input.targetTableId());
                    enqueue(
                            sql,
                            saved.order().orderId(),
                            null,
                            kitchenEventId,
                            "KITCHEN",
                            moveEvent);

                    return remember(sql, key, hash, new Result(View.of(saved), null));
                });
    }

    public Result merge(UUID sourceOrderId, int version, String key, MergeOrderInput input) {
        authorizeMutation(sourceOrderId);
        return concurrentReplay(
                key,
                hash("MERGE:" + sourceOrderId, input),
                () -> mergeOnce(sourceOrderId, version, key, input));
    }

    private Result mergeOnce(UUID sourceOrderId, int version, String key, MergeOrderInput input) {
        String hash = hash("MERGE:" + sourceOrderId, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        if (sourceOrderId.equals(input.targetOrderId())) {
            throw OrderFailure.conflict("CANNOT_MERGE_SAME_ORDER");
        }

        var sourceStored = prepare(sourceOrderId, version);
        var targetStored = repository.get(input.targetOrderId());
        if (sourceStored.order().hasCompletedPayment()
                || targetStored.order().hasCompletedPayment()) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        }

        if (sourceStored.order().status() != Order.Status.DRAFT
                && sourceStored.order().status() != Order.Status.PENDING) {
            throw OrderFailure.conflict("SOURCE_ORDER_NOT_MERGEABLE");
        }
        if (targetStored.order().status() != Order.Status.DRAFT
                && targetStored.order().status() != Order.Status.PENDING) {
            throw OrderFailure.conflict("TARGET_ORDER_NOT_MERGEABLE");
        }

        return transactions.write(
                sql -> {
                    lockKey(sql, key);
                    var repeated = replay(sql, key, hash);
                    if (repeated != null) {
                        return repeated;
                    }

                    var scope = OrderScopeContext.require();
                    for (var item : sourceStored.order().items()) {
                        if (item.status() != Order.Progress.CANCELLED) {
                            targetStored
                                    .order()
                                    .add(
                                            new Order.Item(
                                                    UUID.randomUUID(),
                                                    item.quote(),
                                                    item.quantity(),
                                                    item.note(),
                                                    Order.Progress.DRAFT,
                                                    scope.userId(),
                                                    now()));
                        }
                    }

                    sourceStored.order().discardDraft();
                    repository.save(sql, sourceStored, version);
                    tableEvent(sql, sourceStored, null);

                    var savedTarget = repository.save(sql, targetStored, targetStored.version());
                    return remember(sql, key, hash, new Result(View.of(savedTarget), null));
                });
    }

    public Result split(UUID sourceOrderId, int version, String key, SplitOrderInput input) {
        authorizeMutation(sourceOrderId);
        return concurrentReplay(
                key,
                hash("SPLIT:" + sourceOrderId, input),
                () -> splitOnce(sourceOrderId, version, key, input));
    }

    private Result splitOnce(UUID sourceOrderId, int version, String key, SplitOrderInput input) {
        String hash = hash("SPLIT:" + sourceOrderId, input);
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }

        var sourceStored = prepare(sourceOrderId, version);
        if (sourceStored.order().hasCompletedPayment()) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        }
        if (sourceStored.order().items().size() <= input.orderItemIds().size()) {
            throw OrderFailure.conflict("CANNOT_SPLIT_ALL_ITEMS");
        }

        var splitItemIds = new HashSet<>(input.orderItemIds());
        var splitItems =
                sourceStored.order().items().stream()
                        .filter(i -> splitItemIds.contains(i.orderItemId()))
                        .toList();
        if (splitItems.size() != input.orderItemIds().size()) {
            throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
        }

        return transactions.write(
                sql -> {
                    lockKey(sql, key);
                    var repeated = replay(sql, key, hash);
                    if (repeated != null) {
                        return repeated;
                    }

                    var scope = OrderScopeContext.require();
                    var shift = dependencies.verifyShift(sourceStored.order().shiftId());

                    UUID targetTable =
                            input.newTableId() != null
                                    ? input.newTableId()
                                    : sourceStored.order().tableId();
                    if (input.newTableId() != null) {
                        dependencies.verifyTable(input.newTableId());
                    }

                    var newOrder =
                            new Order(
                                    input.newOrderId(),
                                    scope.tenantId(),
                                    scope.branchId(),
                                    shift,
                                    targetTable,
                                    scope.userId(),
                                    now(),
                                    sourceStored.order().source(),
                                    sourceStored.order().orderType());
                    var createdStored = repository.create(newOrder);

                    for (var item : splitItems) {
                        createdStored
                                .order()
                                .add(
                                        new Order.Item(
                                                UUID.randomUUID(),
                                                item.quote(),
                                                item.quantity(),
                                                item.note(),
                                                Order.Progress.DRAFT,
                                                scope.userId(),
                                                now()));
                        sourceStored.order().remove(item.orderItemId());
                    }

                    repository.save(sql, createdStored, 0);
                    var savedSource = repository.save(sql, sourceStored, version);

                    return remember(sql, key, hash, new Result(View.of(savedSource), null));
                });
    }

    public record OrderPaidEvent(
            UUID eventId,
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            UUID orderId,
            UUID paymentId,
            String paymentMethod,
            BigDecimal amount,
            Instant occurredAt) {}

    public record OrderRefundEvent(
            String action,
            UUID eventId,
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            UUID orderId,
            UUID refundId,
            String paymentMethod,
            BigDecimal amount,
            String reason,
            Instant occurredAt) {}

    public record InventoryReverseEvent(
            String action,
            UUID eventId,
            UUID operationKey,
            UUID sourcePartId,
            String reason) {}

    public Operation operation(UUID id, UUID operationId) {
        return transactions.read(
                sql -> {
                    repository.load(sql, id, false);
                    var scope = OrderScopeContext.require();
                    Integer batchExists =
                            sql.queryForObject(
                                    "SELECT count(*) FROM order_send_batches WHERE tenant_id=? AND"
                                            + " branch_id=? AND order_id=? AND batch_id=?",
                                    Integer.class,
                                    scope.tenantId(),
                                    scope.branchId(),
                                    id,
                                    operationId);
                    var deliveries =
                            sql.query(
                                    "SELECT"
                                        + " event_id,target,acknowledged_at,attempts,last_error,quarantined"
                                        + " FROM order_outbox WHERE tenant_id=? AND branch_id=? AND"
                                        + " order_id=? AND operation_id=? ORDER BY target,event_id",
                                    (rs, n) ->
                                            new Delivery(
                                                    rs.getObject(1, UUID.class),
                                                    rs.getString(2),
                                                    rs.getTimestamp(3) != null,
                                                    rs.getInt(4),
                                                    rs.getString(5),
                                                    rs.getBoolean(6)),
                                    scope.tenantId(),
                                    scope.branchId(),
                                    id,
                                    operationId);
                    if ((batchExists == null || batchExists != 1) && deliveries.isEmpty()) {
                        throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
                    }
                    return new Operation(
                            operationId,
                            id,
                            !deliveries.isEmpty()
                                            && deliveries.stream().allMatch(Delivery::acknowledged)
                                    ? "ACKNOWLEDGED"
                                    : deliveries.stream().anyMatch(Delivery::quarantined)
                                            ? "ATTENTION_REQUIRED"
                                            : "PENDING",
                            deliveries);
                });
    }

    private Stored prepare(UUID id, int version) {
        var stored = repository.get(id);
        if (stored.order().orderType() == Order.Type.TAKEAWAY) {
            requireTakeawayActor();
        }
        return requireVersion(stored, version);
    }

    private static Stored requireVersion(Stored stored, int version) {
        if (stored.version() != version) {
            throw new OrderFailure(412, "STALE_ORDER_VERSION");
        }
        return stored;
    }

    private Result commit(
            Stored prepared, int expectedVersion, String key, String hash, Order.Batch batch) {
        return transactions.write(
                sql -> {
                    lockKey(sql, key);
                    var repeated = replay(sql, key, hash);
                    if (repeated != null) {
                        return repeated;
                    }
                    var saved = repository.save(sql, prepared, expectedVersion);
                    UUID operationId = batch == null ? null : batch.batchId();
                    tableEvent(sql, saved, operationId);
                    if (batch != null) {
                        var grouped =
                                batch.parts().stream()
                                        .collect(Collectors.groupingBy(Order.Part::ticketId));
                        grouped.forEach(
                                (ticket, parts) -> {
                                    UUID eventId = ticket;
                                    var itemIds =
                                            parts.stream()
                                                    .map(Order.Part::orderItemId)
                                                    .collect(Collectors.toSet());
                                    String orderCode =
                                            "ORD-"
                                                    + prepared.order()
                                                            .orderId()
                                                            .toString()
                                                            .substring(0, 8)
                                                            .toUpperCase();
                                    var legacy =
                                            new KitchenEvent(
                                                    eventId,
                                                    prepared.order().orderId(),
                                                    batch.batchId(),
                                                    ticket,
                                                    parts.getFirst().prepAreaId(),
                                                    batch.committedAt(),
                                                    parts,
                                                    prepared.order().items().stream()
                                                            .filter(
                                                                    i ->
                                                                            itemIds.contains(
                                                                                    i
                                                                                            .orderItemId()))
                                                            .toList(),
                                                    prepared.order().tableId(),
                                                    orderCode);
                                    Object payload =
                                            prepared.order().orderType() == Order.Type.DINE_IN
                                                    ? legacy
                                                    : new TakeawayKitchenEvent(
                                                            2,
                                                            legacy.eventId(),
                                                            legacy.orderId(),
                                                            legacy.batchId(),
                                                            legacy.ticketId(),
                                                            legacy.prepAreaId(),
                                                            legacy.committedAt(),
                                                            legacy.parts(),
                                                            legacy.items(),
                                                            Order.Type.TAKEAWAY,
                                                            prepared.order().queueNo(),
                                                            prepared.order()
                                                                    .queueContext()
                                                                    .businessDate(),
                                                            orderCode);
                                    enqueue(
                                            sql,
                                            prepared.order().orderId(),
                                            operationId,
                                            eventId,
                                            "KITCHEN",
                                            payload);
                                });
                    }
                    return remember(sql, key, hash, new Result(View.of(saved), operationId));
                });
    }

    public record TableEvent(
            UUID eventId,
            UUID tableId,
            UUID orderId,
            long claimEpoch,
            int orderVersion,
            String status,
            Instant occurredAt) {}

    public record KitchenEvent(
            UUID eventId,
            UUID orderId,
            UUID batchId,
            UUID ticketId,
            UUID prepAreaId,
            Instant committedAt,
            List<Order.Part> parts,
            List<Order.Item> items,
            UUID tableId,
            String orderCode) {
        public KitchenEvent(
                UUID eventId,
                UUID orderId,
                UUID batchId,
                UUID ticketId,
                UUID prepAreaId,
                Instant committedAt,
                List<Order.Part> parts,
                List<Order.Item> items) {
            this(eventId, orderId, batchId, ticketId, prepAreaId, committedAt, parts, items, null, null);
        }
    }

    public record TakeawayKitchenEvent(
            int schemaVersion,
            UUID eventId,
            UUID orderId,
            UUID batchId,
            UUID ticketId,
            UUID prepAreaId,
            Instant committedAt,
            List<Order.Part> parts,
            List<Order.Item> items,
            Order.Type orderType,
            String queueNo,
            LocalDate businessDate,
            String orderCode) {
        public TakeawayKitchenEvent(
                int schemaVersion,
                UUID eventId,
                UUID orderId,
                UUID batchId,
                UUID ticketId,
                UUID prepAreaId,
                Instant committedAt,
                List<Order.Part> parts,
                List<Order.Item> items,
                Order.Type orderType,
                String queueNo,
                LocalDate businessDate) {
            this(
                    schemaVersion,
                    eventId,
                    orderId,
                    batchId,
                    ticketId,
                    prepAreaId,
                    committedAt,
                    parts,
                    items,
                    orderType,
                    queueNo,
                    businessDate,
                    null);
        }
    }

    private void triggerFastDispatch() {
        if (outbox != null) {
            try {
                outbox.dispatchAsync(OrderScopeContext.require());
            } catch (Exception ignored) {
                // Outbox scheduled poll remains the durable safety net.
            }
        }
    }

    private void tableEvent(JdbcOperations sql, Stored stored, UUID operationId) {
        if (stored.order().orderType() == Order.Type.TAKEAWAY) {
            return;
        }
        UUID event = UUID.randomUUID();
        enqueue(
                sql,
                stored.order().orderId(),
                operationId,
                event,
                "TABLE",
                new TableEvent(
                        event,
                        stored.order().tableId(),
                        stored.order().orderId(),
                        stored.claimEpoch(),
                        stored.version(),
                        stored.order().holdsTable() ? "OCCUPIED" : "AVAILABLE",
                        Instant.now()));
    }

    private void enqueue(
            JdbcOperations sql,
            UUID id,
            UUID operationId,
            UUID eventId,
            String target,
            Object payload) {
        var scope = OrderScopeContext.require();
        sql.update(
                "INSERT INTO"
                    + " order_outbox(event_id,tenant_id,branch_id,order_id,operation_id,target,payload,actor_id,actor_role,created_at)"
                    + " VALUES(?,?,?,?,?,?,?::jsonb,?,?,CURRENT_TIMESTAMP)",
                eventId,
                scope.tenantId(),
                scope.branchId(),
                id,
                operationId,
                target,
                repository.encode(payload),
                scope.userId(),
                scope.role().name());
    }

    private Result replay(String key, String hash) {
        if (key == null || !key.matches("[!-~]{1,64}")) {
            throw new OrderFailure(400, "INVALID_IDEMPOTENCY_KEY");
        }
        return transactions.read(sql -> replay(sql, key, hash));
    }

    private Result replay(JdbcOperations sql, String key, String hash) {
        var scope = OrderScopeContext.require();
        var rows =
                sql.query(
                        "SELECT request_hash,response FROM order_operations WHERE tenant_id=? AND"
                                + " branch_id=? AND idempotency_key=?",
                        (rs, n) -> {
                            if (!hash.equals(rs.getString(1))) {
                                throw OrderFailure.conflict("IDEMPOTENCY_PAYLOAD_MISMATCH");
                            }
                            return repository.decode(rs.getString(2), Result.class);
                        },
                        scope.tenantId(),
                        scope.branchId(),
                        key);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void lockKey(JdbcOperations sql, String key) {
        var scope = OrderScopeContext.require();
        sql.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                scope.tenantId() + ":" + scope.branchId() + ":" + key);
    }

    private Result remember(JdbcOperations sql, String key, String hash, Result result) {
        var scope = OrderScopeContext.require();
        sql.update(
                "INSERT INTO order_operations VALUES(?,?,?,?,?,?::jsonb,CURRENT_TIMESTAMP)",
                scope.tenantId(),
                scope.branchId(),
                key,
                hash,
                result.order().orderId(),
                repository.encode(result));
        return result;
    }

    private String hash(String action, Object value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            (action + "\n" + repository.encode(value))
                                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void validateOptions(ItemInput input) {
        if (new HashSet<>(input.optionItemIds()).size() != input.optionItemIds().size()) {
            throw new OrderFailure(400, "DUPLICATE_OPTION");
        }
    }

    private Result concurrentReplay(String key, String hash, Supplier<Result> action) {
        try {
            return action.get();
        } catch (OrderFailure failure) {
            // A concurrent retry may have committed while this request was preparing or contacting
            // an owner.
            // The committed binding wins even if that made this request stale or its owner
            // unavailable.
            var repeated = replay(key, hash);
            if (repeated != null) {
                return repeated;
            }
            throw failure;
        }
    }

    private void requireTakeawayActor() {
        if (OrderScopeContext.require().role() != OrderScope.Role.CASHIER) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
    }

    private Order.OpenShift verifyOpenShift(UUID shiftId, UUID tenantId, UUID branchId) {
        var shift = dependencies.verifyShift(shiftId);
        if (!shiftId.equals(shift.shiftId())) {
            throw new OrderFailure(503, "INVALID_SHIFT_AUTHORITY");
        }
        shift.require(tenantId, branchId);
        return shift;
    }

    private void authorizeMutation(UUID id) {
        if (repository.get(id).order().orderType() == Order.Type.TAKEAWAY) {
            requireTakeawayActor();
        }
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
