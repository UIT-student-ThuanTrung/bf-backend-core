package com.bf.order.service;

import org.springframework.core.env.Profiles;
import org.springframework.core.env.Environment;
import java.util.HashMap;
import java.util.Locale;
import com.bf.order.domain.OrderLookup;

import com.bf.order.api.OrderApi.ApplyDiscountInput;
import com.bf.order.api.OrderApi.ApplyServiceFeeInput;
import com.bf.order.api.OrderApi.ApprovedDiscountInput;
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
import com.bf.order.domain.SentItemChange;
import com.bf.order.api.OrderApi.SentCancellation;
import com.bf.order.domain.RecipeReferenceSet;
import com.bf.order.domain.TakeawayPolicy;
import com.bf.order.dto.request.RefundOrderRequest;
import com.bf.order.integration.ItemPinClient;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.BillAllocation;
import com.bf.order.persistence.DiscountApprovals;
import com.bf.order.persistence.OrderRepository;
import com.bf.order.persistence.OrderRepository.Stored;
import com.bf.order.persistence.OrderShiftSeal;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.persistence.TableLines;
import com.bf.order.security.OrderScope;
import com.fasterxml.jackson.annotation.JsonInclude;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
import java.util.Comparator;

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
    private final DemoDiscountPolicy demoDiscountPolicy;
    private final ItemPinClient itemPinClient;

    public OrderService(
            OrderRepository repository,
            OrderTransactionExecutor transactions,
            OrderDependencies dependencies) {
        this(repository, transactions, dependencies, null);
    }

    public OrderService(
            OrderRepository repository,
            OrderTransactionExecutor transactions,
            OrderDependencies dependencies,
            OrderOutbox outbox) {
        this(repository, transactions, dependencies, outbox, null);
    }

    OrderService(
            OrderRepository repository,
            OrderTransactionExecutor transactions,
            OrderDependencies dependencies,
            OrderOutbox outbox,
            DemoDiscountPolicy demoDiscountPolicy) {
        this(repository, transactions, dependencies, outbox, demoDiscountPolicy, null);
    }

    @Autowired
    OrderService(
            OrderRepository repository,
            OrderTransactionExecutor transactions,
            OrderDependencies dependencies,
            @Autowired(required = false) OrderOutbox outbox,
            DemoDiscountPolicy demoDiscountPolicy,
            ItemPinClient itemPinClient) {
        this.repository = repository;
        this.transactions = transactions;
        this.dependencies = dependencies;
        this.outbox = outbox;
        this.demoDiscountPolicy = demoDiscountPolicy;
        this.itemPinClient = itemPinClient;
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

    @Autowired
    private Environment environment;

    @Value("${order.refund.window.minutes:1440}")
    private int refundWindowMinutes = 1440;

    private boolean needsOwner(Order order) {
        if (order.status() != Order.Status.PAID && order.status() != Order.Status.PARTIALLY_REFUNDED) {
            return false;
        }
        var paidAt = order.payments().stream().filter(payment -> "COMPLETED".equals(payment.status()))
                .map(Order.Payment::paidAt).max(Instant::compareTo);
        return paidAt.isEmpty() || !now().isBefore(paidAt.get().plus(refundWindowMinutes, ChronoUnit.MINUTES));
    }

    public List<OrderLookup> lookup(boolean reviews, String search, int page) {
        return lookup(reviews, search, page, null);
    }

    public List<OrderLookup> lookup(boolean reviews, String search, int page, OrderLookup.Filters filters) {
        var role = OrderScopeContext.require().role();
        if (role != OrderScope.Role.OWNER && role != OrderScope.Role.MANAGER) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
        if (page < 0 || page > 100000 || !search.matches("[a-zA-Z0-9_-]{0,36}")) {
            throw new OrderFailure(400, "INVALID_ORDER_SEARCH");
        }
        if (filters != null) {
            if (role != OrderScope.Role.OWNER) {
                throw new OrderFailure(403, "FORBIDDEN");
            }
            if (reviews || (filters.from() != null && filters.to() != null && filters.to().isBefore(filters.from()))
                    || (filters.method() != null && !List.of("CASH", "VIETQR", "CARD", "OTHER").contains(filters.method()))) {
                throw new OrderFailure(400, "INVALID_ORDER_SEARCH");
            }
            return repository.management(search.toLowerCase(Locale.ROOT), page, filters);
        }
        return repository.lookup(reviews, search.toLowerCase(Locale.ROOT), page);
    }

    public View get(UUID id) {
        var stored = repository.get(id);
        return View.of(stored, needsOwner(stored.order()));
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
                    TableReservations.claim(sql, input.tableId(), input.reservationId());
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
        requireNoSavedDiscount(stored.order());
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
        refreshDemoFee(stored.order());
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
        requireNoSavedDiscount(stored.order());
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
        refreshDemoFee(stored.order());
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
        requireNoSavedDiscount(stored.order());
        stored.order().remove(itemId);
        refreshDemoFee(stored.order());
        return commit(stored, version, key, hash, null);
    }

    public Result discard(UUID id, int version, String key, String reason) {
        authorizeMutation(id);
        if (reason == null) {
            var prior = replay(key, hash("DISCARD", id));
            if (prior != null) {
                return prior;
            }
        }
        if (reason == null || reason.isBlank() || reason.length() > 250 || reason.indexOf(0) >= 0) {
            throw new OrderFailure(400, "INVALID_DISCARD_REASON");
        }
        String text = reason.strip();
        String digest = hash("DISCARD:" + id + ":" + OrderScopeContext.require().userId(), text);
        return concurrentReplay(key, digest, () -> {
            var prior = replay(key, digest);
            if (prior != null) {
                return prior;
            }
            var stored = prepare(id, version);
            stored.order().discardDraft();
            return commit(stored, version, key, digest, null, null, Map.of(), text);
        });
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
        Map<UUID, String> modes = new HashMap<>();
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
                    dependencies.quoteForSend(
                            new ItemInput(
                                    item.quote().variantId(),
                                    item.quantity(),
                                    item.quote().options().stream()
                                            .map(Order.Option::optionItemId)
                                            .toList(),
                                    item.note()), modes);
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
        for (var part : batch.parts()) {
            if (!part.prepAreaId().equals(quotes.get(part.orderItemId()).prepAreaId())) {
                throw OrderFailure.conflict("PREPARATION_ROUTE_CHANGED");
            }
        }
        var result = commit(stored, version, key, hash, batch, null, modes);
        triggerFastDispatch();
        return result;
    }

    public Result applyDiscounts(UUID id, int version, String key, ApplyDiscountInput input) {
        authorizeMutation(id);
        if (demoDiscountPolicy != null) {
            demoDiscountPolicy.authorizeActor(OrderScopeContext.require());
        }
        String fingerprint = hash("DISCOUNT:" + id, input);
        return concurrentReplay(key, fingerprint, () -> applyDiscountsOnce(id, version, key, input, fingerprint));
    }

    public boolean demoDiscountsAvailable(UUID id) {
        var order = repository.get(id).order();
        try {
            requireDemoDiscounts(order);
            return true;
        } catch (OrderFailure unavailable) {
            return false;
        }
    }

    public Result applyDemoDiscounts(UUID id, int version, String key, ApplyDiscountInput input) {
        requireDemoDiscounts(repository.get(id).order());
        var actor = OrderScopeContext.require();
        String fingerprint = hash("DEMO_DISCOUNT:" + id + ":" + version + ":" + actor.userId(), input);
        return concurrentReplay(key, fingerprint, () -> applyDiscountsOnce(id, version, key, input, fingerprint));
    }

    private UUID requireDemoDiscounts(Order order) {
        if (demoDiscountPolicy == null) {
            throw new OrderFailure(503, "DISCOUNT_POLICY_UNAVAILABLE");
        }
        var actor = OrderScopeContext.require();
        demoDiscountPolicy.requireOptIn(actor);
        if ((order.status() != Order.Status.DRAFT && order.status() != Order.Status.PENDING)
                || order.hasCompletedPayment()) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        }
        return requireOriginalPos(order, actor);
    }

    public List<ItemPinClient.DiscountApprover> demoDiscountApprovers(UUID id) {
        if (itemPinClient == null) {
            throw new OrderFailure(503, "DISCOUNT_APPROVAL_UNAVAILABLE");
        }
        UUID deviceId = requireDemoDiscounts(repository.get(id).order());
        return itemPinClient.discountApprovers(deviceId);
    }

    private Result applyDiscountsOnce(
            UUID id, int version, String key, ApplyDiscountInput input, String hash) {
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = prepare(id, version);
        if (demoDiscountPolicy != null) {
            demoDiscountPolicy.verify(OrderScopeContext.require(), stored.order(), input);
        }
        stored.order()
                .applyDiscounts(
                        input.orderDiscount(),
                        input.lineDiscounts(),
                        OrderScopeContext.require().userId(),
                        now());
        refreshDemoFee(stored.order());
        return commit(stored, version, key, hash, null);
    }

    public Result approveDiscounts(UUID id, int version, String key, ApprovedDiscountInput input) {
        authorizeMutation(id);
        var scope = OrderScopeContext.require();
        if (input.approverId().equals(scope.userId())) {
            throw new OrderFailure(403, "INDEPENDENT_APPROVER_REQUIRED");
        }
        String fingerprint = hash("DISCOUNT_APPROVAL:" + id + ":" + version + ":"
                + scope.userId() + ":" + input.approverId(), input.discount());
        return concurrentReplay(key, fingerprint, () -> approveDiscountsOnce(id, version, key, input, fingerprint));
    }

    private Result approveDiscountsOnce(
            UUID id, int version, String key, ApprovedDiscountInput input, String fingerprint) {
        var replay = replay(key, fingerprint);
        if (replay != null) {
            return replay;
        }
        if (demoDiscountPolicy == null || itemPinClient == null) {
            throw new OrderFailure(503, "DISCOUNT_APPROVAL_UNAVAILABLE");
        }

        var stored = prepare(id, version);
        var scope = OrderScopeContext.require();
        var order = stored.order();
        demoDiscountPolicy.verifyForApproval(scope, order, input.discount());
        UUID deviceId = requireOriginalPos(order, scope);

        order.applyDiscounts(
                input.discount().orderDiscount(), input.discount().lineDiscounts(), scope.userId(), now());
        demoDiscountPolicy.refreshFee(order, now());
        var requestId = UUID.randomUUID();
        var binding = new ItemPinClient.DiscountBinding(id, version, fingerprint);
        Instant issuedAt = itemPinClient.verifyDiscount(
                requestId, deviceId, input.approverId(), input.pin(), binding);
        var approval = new DiscountApprovals.Grant(
                requestId, id, version, deviceId, input.approverId(), fingerprint, issuedAt);
        return commit(stored, version, key, fingerprint, null, approval);
    }

    public Result applyServiceFee(UUID id, int version, String key, ApplyServiceFeeInput input) {
        authorizeMutation(id);
        if (demoDiscountPolicy != null) {
            demoDiscountPolicy.verifyFee(OrderScopeContext.require());
        }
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
        requireTableActor(true);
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
        String reference = input.manualQrRefundReference();
        var request = new RefundOrderRequest(input.reason(), reference == null ? null : reference.strip(),
                input.orderItemIds(), input.ownerPin());
        String hash = hash("REFUND:" + id, request);
        return concurrentReplay(key, hash, () -> refundOnce(id, version, key, request, hash));
    }

    private Result refundOnce(UUID id, int version, String key, RefundOrderRequest input, String hash) {
        var replay = replay(key, hash);
        if (replay != null) {
            return replay;
        }
        var stored = requireVersion(repository.get(id), version);
        verifyOpenShift(stored.order().shiftId(), stored.order().tenantId(), stored.order().branchId());
        boolean overdue = needsOwner(stored.order());
        var lines = input.orderItemIds();
        boolean byItem = lines != null || stored.order().status() == Order.Status.PARTIALLY_REFUNDED;
        var amount = byItem ? itemRefundAmount(stored, lines) : null;
        stored.order().refund(input.reason(), byItem && amount.compareTo(remainingBalance(stored)) < 0);
        var payments = stored.order().payments().stream()
                .filter(payment -> "COMPLETED".equals(payment.status()))
                .toList();
        String reference = input.manualQrRefundReference();
        var allocations = refundAllocations(payments, amount, stored.order().paidTotal().subtract(remainingBalance(stored)));
        requireManualQrRefundReference(allocations.stream().map(RefundAllocation::payment).toList(), reference);

        var scope = OrderScopeContext.require();
        var approval = overdue ? approveRefund(id, version, key, hash, input.ownerPin()) : null;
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
                            if (approval != null) {
                                recordRefundApproval(sql, id, version, approval);
                            }
                            if (saved.order().status() == Order.Status.REFUNDED) {
                                tableEvent(sql, saved, refundOpId);
                            }
                            var refunded = new ArrayList<>(stored.refundedItemIds());
                            if (lines != null) {
                                refunded.addAll(lines);
                            }
                            saved = new Stored(saved.order(), saved.version(), saved.claimEpoch(), List.copyOf(refunded));
                            boolean includeLines = lines != null;
                            for (var allocation : allocations) {
                                var payment = allocation.payment();
                                UUID refundId = UUID.randomUUID();
                                String refundReference = "VIETQR".equals(payment.paymentMethod()) ? reference : null;
                                int inserted = sql.update(
                                        """
                                        INSERT INTO order_refunds
                                            (refund_id,tenant_id,branch_id,order_id,shift_id,
                                             payment_method,amount,reason,refunded_by,refunded_at,
                                             manual_qr_refund_reference,order_item_ids)
                                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?::uuid[])
                                        ON CONFLICT (tenant_id,manual_qr_refund_reference)
                                            WHERE manual_qr_refund_reference IS NOT NULL DO NOTHING
                                        """,
                                        refundId,
                                        scope.tenantId(),
                                        scope.branchId(),
                                        saved.order().orderId(),
                                        saved.order().shiftId(),
                                        payment.paymentMethod(),
                                        allocation.amount(),
                                        input.reason(),
                                        scope.userId(),
                                        Timestamp.from(refundedAt),
                                        refundReference,
                                        !includeLines ? null : lines.stream().map(UUID::toString)
                                                .collect(Collectors.joining(",", "{", "}")));
                                includeLines = false;
                                if (inserted == 0) {
                                    throw new OrderFailure(409, "MANUAL_QR_REFUND_REFERENCE_ALREADY_USED");
                                }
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
                                                allocation.amount(),
                                                input.reason(),
                                                refundedAt,
                                                refundReference);
                                enqueue(
                                        sql,
                                        saved.order().orderId(),
                                        refundOpId,
                                        cfEventId,
                                        "CASHFLOW",
                                        refundEvent);
                            }

                            // Keep refund settlement independent of KDS. No reversal and no new sale.
                            linkRefundWaste(sql, saved.order(), refundOpId, lines);
                            var view = View.of(saved, needsOwner(saved.order()));
                            return remember(sql, key, hash, new Result(view, refundOpId));
                        });
        triggerFastDispatch();
        return result;
    }

    private record RefundWaste(String action, UUID eventId, UUID sourcePartId, UUID orderId,
            UUID orderItemId, UUID refundOperationId, UUID consumptionEventId) {}

    private void linkRefundWaste(JdbcOperations sql, Order order, UUID refund, List<UUID> lines) {
        var scope = OrderScopeContext.require();
        var selected = order.items().stream().filter(i -> i.status() != Order.Progress.CANCELLED)
                .map(Order.Item::orderItemId).filter(id -> lines == null || lines.contains(id))
                .collect(Collectors.toSet());
        var events = sql.query("""
                SELECT event_id,payload->>'sourcePartId',payload->>'orderItemId' FROM order_outbox
                WHERE tenant_id=? AND branch_id=? AND order_id=? AND target='INVENTORY'
                  AND payload->>'action'='CHECK_PART' AND payload->>'trigger'='DONE'
                """, (r, n) -> new RefundWaste("REFUND_WASTE", UUID.randomUUID(),
                        UUID.fromString(r.getString(2)), order.orderId(), UUID.fromString(r.getString(3)),
                        refund, r.getObject(1, UUID.class)), scope.tenantId(), scope.branchId(), order.orderId());
        for (var event : events) {
            if (selected.contains(event.orderItemId())) {
                enqueue(sql, order.orderId(), null, event.eventId(), "INVENTORY", event);
            }
        }
    }

    private ItemPinClient.RefundApproval approveRefund(UUID id, int version, String key, String hash, String pin) {
        var scope = OrderScopeContext.require();
        if (scope.role() != OrderScope.Role.MANAGER || pin == null || itemPinClient == null) {
            throw new OrderFailure(403, "REFUND_OWNER_REQUIRED");
        }
        UUID device = dependencies.currentPos();
        String binding = hash("REFUND_APPROVAL:" + id + ":" + version + ":" + scope.userId() + ":" + device,
                List.of(key, hash));
        return itemPinClient.verifyRefund(device, id, version, binding, pin);
    }

    private void recordRefundApproval(JdbcOperations sql, UUID id, int version, ItemPinClient.RefundApproval approval) {
        var scope = OrderScopeContext.require();
        int inserted = sql.update(
                """
                INSERT INTO order_refund_approval_uses
                (tenant_id,branch_id,approval_id,order_id,version,device_id,requester_id,approver_id,fingerprint,approved_at)
                SELECT ?,?,?,?,?,?,?,?,?,decision.approved_at
                FROM (SELECT CAST(? AS timestamptz) approved_at) decision
                WHERE decision.approved_at > clock_timestamp() - interval '5 minutes'
                  AND decision.approved_at <= clock_timestamp() + interval '5 seconds'
                ON CONFLICT DO NOTHING
                """,
                scope.tenantId(), scope.branchId(), approval.requestId(), id, version, approval.deviceId(),
                scope.userId(), approval.approverId(), approval.fingerprint(), Timestamp.from(approval.issuedAt()));
        if (inserted != 1) {
            throw new OrderFailure(403, "REFUND_APPROVAL_INVALID");
        }
    }

    private BigDecimal remainingBalance(Stored stored) {
        var refunded = stored.order().totals().groups().stream().flatMap(group -> group.lines().stream())
                .filter(line -> stored.refundedItemIds().contains(line.orderItemId()))
                .map(line -> line.gross()).reduce(BigDecimal.ZERO, BigDecimal::add);
        return stored.order().paidTotal().subtract(refunded);
    }

    private record RefundAllocation(Order.Payment payment, BigDecimal amount) {}

    // Paid lines are not tied to tenders. Consume cash first across successive item refunds.
    private List<RefundAllocation> refundAllocations(
            List<Order.Payment> payments, BigDecimal amount, BigDecimal alreadyRefunded) {
        if (amount == null) {
            return payments.stream().map(p -> new RefundAllocation(p, p.amount())).toList();
        }
        var result = new ArrayList<RefundAllocation>();
        for (String method : List.of("CASH", "VIETQR")) {
            var matching = payments.stream().filter(p -> method.equals(p.paymentMethod())).toList();
            var total = matching.stream().map(Order.Payment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            var used = total.min(alreadyRefunded);
            alreadyRefunded = alreadyRefunded.subtract(used);
            var portion = amount.min(total.subtract(used));
            if (portion.signum() > 0) {
                result.add(new RefundAllocation(matching.getFirst(), portion));
                amount = amount.subtract(portion);
            }
        }
        if (amount.signum() != 0 || alreadyRefunded.signum() != 0) {
            throw OrderFailure.conflict("INVALID_REFUND_ITEMS");
        }
        return result;
    }

    private BigDecimal itemRefundAmount(Stored stored, List<UUID> lines) {
        var order = stored.order();
        var payments = order.payments().stream().filter(payment -> "COMPLETED".equals(payment.status())).toList();
        long qrCount = payments.stream().filter(payment -> "VIETQR".equals(payment.paymentMethod())).count();
        if (order.paidSnapshot() == null || order.paidTotal().compareTo(order.finalPayable()) != 0
                || payments.isEmpty()
                || qrCount > 1 || payments.stream().anyMatch(payment ->
                        !"CASH".equals(payment.paymentMethod()) && !"VIETQR".equals(payment.paymentMethod()))) {
            throw OrderFailure.conflict("ITEM_REFUND_UNSUPPORTED");
        }
        var remaining = remainingBalance(stored);
        if (lines == null) {
            return remaining;
        }
        var requested = new HashSet<>(lines);
        if (requested.isEmpty() || requested.size() != lines.size() || requested.contains(null)
                || stored.refundedItemIds().stream().anyMatch(requested::contains)) {
            throw OrderFailure.conflict("INVALID_REFUND_ITEMS");
        }
        var amount = order.paidSnapshot().groups().stream().flatMap(group -> group.lines().stream())
                .filter(line -> requested.remove(line.orderItemId()))
                .map(line -> line.gross()).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (!requested.isEmpty() || amount.signum() <= 0 || amount.compareTo(remaining) > 0) {
            throw OrderFailure.conflict("INVALID_REFUND_ITEMS");
        }
        return amount;
    }

    private void requireManualQrRefundReference(List<Order.Payment> payments, String reference) {
        var qr = payments.stream().filter(payment -> "VIETQR".equals(payment.paymentMethod())).toList();
        if (qr.isEmpty()) {
            if (reference != null) {
                throw new OrderFailure(400, "MANUAL_QR_REFUND_REFERENCE_INVALID");
            }
            return;
        }
        if (qr.size() != 1 || payments.stream().anyMatch(payment ->
                !"VIETQR".equals(payment.paymentMethod()) && !"CASH".equals(payment.paymentMethod()))) {
            throw new OrderFailure(409, "MANUAL_QR_REFUND_PAYMENT_UNSUPPORTED");
        }
        if (reference == null || reference.isEmpty()) {
            throw new OrderFailure(400, "MANUAL_QR_REFUND_REFERENCE_REQUIRED");
        }
        if (reference.length() > 128 || reference.equals(qr.getFirst().transactionReference())) {
            throw new OrderFailure(400, "MANUAL_QR_REFUND_REFERENCE_INVALID");
        }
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

    public List<SentItemChange.Fact> preparation(UUID id, UUID line) {
        var order = repository.get(id).order();
        var role = OrderScopeContext.require().role();
        if (role != OrderScope.Role.CASHIER && role != OrderScope.Role.MANAGER) {
            throw new OrderFailure(403, "ITEM_CHANGE_FORBIDDEN");
        }
        var ids = order.batches().stream().flatMap(batch -> batch.parts().stream())
                .filter(part -> line.equals(part.orderItemId())).map(Order.Part::partId).collect(Collectors.toSet());
        if (ids.isEmpty()) {
            throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
        }
        var facts = dependencies.preparation(line);
        if (facts == null || facts.size() != ids.size()
                || facts.stream().anyMatch(f -> f.state() == null || !ids.remove(f.partId()))) {
            throw OrderFailure.conflict("PREPARATION_UNVERIFIED");
        }
        return facts.stream().sorted(Comparator.comparing(SentItemChange.Fact::partId)).toList();
    }

    private record CancelRequest(
            String action, UUID eventId, UUID orderId, UUID orderItemId, int version, String reason,
            List<UUID> expectedPartIds, Map<UUID, String> expectedPartStates,
            SentItemChange.Decision decision, Order.Item replacement, UUID reviewer, UUID approvalId) {}

    public Result requestCancellation(UUID id, UUID line, int version, String key, SentCancellation input) {
        authorizeMutation(id);
        var actor = OrderScopeContext.require();
        if (actor.role() != OrderScope.Role.CASHIER && actor.role() != OrderScope.Role.MANAGER) {
            throw new OrderFailure(403, "ITEM_CHANGE_FORBIDDEN");
        }
        var safe = new SentCancellation(input.reason(), input.quantity(), input.note(),
                input.approverId(), null, input.actuals(), input.expected());
        String hash = hash("POS_CANCEL:" + actor.userId() + ":" + id + ":" + line + ":" + version, safe);
        return concurrentReplay(key, hash, () -> {
            var previous = replay(key, hash);
            if (previous != null) {
                return previous;
            }
            var stored = prepare(id, version);
            requireNoSavedDiscount(stored.order());
            var item = stored.order().items().stream().filter(row -> line.equals(row.orderItemId()))
                    .findFirst().orElseThrow(() -> new OrderFailure(404, "RESOURCE_NOT_FOUND"));
            SentItemChange.Reason reason;
            try {
                reason = SentItemChange.Reason.valueOf(input.reason());
            } catch (IllegalArgumentException invalid) {
                throw new OrderFailure(400, "ITEM_REASON_REQUIRED");
            }
            boolean edit = input.quantity() != null;
            var change = new SentItemApprovalService.Change(line, edit ? SentItemChange.Operation.REPLACE
                    : SentItemChange.Operation.CANCEL, reason, input.note(), edit ? input.quantity() : item.quantity(),
                    input.actuals() == null ? List.of() : input.actuals());
            var quote = edit ? dependencies.quote(new ItemInput(item.quote().variantId(), input.quantity(),
                    item.quote().options().stream().map(Order.Option::optionItemId).toList(), input.note())) : null;
            if (edit && (quote.unitPriceSnapshot().compareTo(item.quote().unitPriceSnapshot()) != 0
                    || !quote.options().equals(item.quote().options()) || !quote.vatRate().equals(item.quote().vatRate()))) {
                throw OrderFailure.conflict("ITEM_PRICE_CHANGED");
            }
            var approvals = new SentItemApprovalService(repository, dependencies, transactions, itemPinClient);
            var assessment = approvals.assess(stored, change, quote);
            if (!assessment.facts().equals(input.expected())) {
                throw OrderFailure.conflict("PREPARATION_CHANGED");
            }
            if (assessment.decision().independentPin() && (input.approverId() == null || input.pin() == null)) {
                throw new OrderFailure(403, "ITEM_APPROVAL_REQUIRED");
            }
            if (!assessment.decision().independentPin() && (input.pin() != null || input.approverId() != null)) {
                throw OrderFailure.conflict("PREPARATION_CHANGED");
            }
            if (actor.userId().equals(input.approverId())) {
                throw new OrderFailure(403, "INDEPENDENT_APPROVER_REQUIRED");
            }
            var replacement = edit ? new Order.Item(UUID.randomUUID(), quote, input.quantity(), input.note(),
                    Order.Progress.DRAFT, actor.userId(), now()) : null;
            var before = View.of(stored);
            stored.order().applySentChange(line, assessment.decision(), reason, input.note(), replacement,
                    actor.userId(), input.approverId());
            UUID permit = assessment.decision().independentPin()
                    ? approvals.approve(assessment, input.approverId(), input.pin()).approvalId() : null;
            UUID operation = UUID.randomUUID();
            var result = transactions.write(sql -> {
                lockKey(sql, key);
                var replayed = replay(sql, key, hash);
                if (replayed != null) {
                    return replayed;
                }
                var reviewer = approvals.consume(sql, assessment, permit);
                repository.requireNoPendingCancellation(sql, id);
                if (Boolean.TRUE.equals(sql.queryForObject("""
                        SELECT EXISTS(SELECT 1 FROM order_outbox
                        WHERE tenant_id=? AND branch_id=? AND target='INVENTORY'
                        AND payload->>'action'='CHECK_PART' AND payload->>'orderItemId'=?
                        AND payload->>'trigger'='SENT_WITHOUT_KDS')
                        """, Boolean.class, actor.tenantId(), actor.branchId(), line.toString()))) {
                    throw OrderFailure.conflict("NO_KDS_CHANGE_LOCKED");
                }
                var states = assessment.facts().stream().collect(Collectors.toMap(
                        SentItemChange.Fact::partId, part -> part.state().name()));
                var event = new CancelRequest("CANCEL_REQUESTED", operation, id, line, version, reason.name(),
                        List.copyOf(states.keySet()), states, assessment.decision(), replacement, reviewer, permit);
                enqueue(sql, id, operation, operation, "KITCHEN", event);
                return remember(sql, key, hash, new Result(before, operation));
            });
            triggerFastDispatch();
            return result;
        });
    }

    // The outbox receipt, financial edit and any table release must commit together.
    void finishCancellation(JdbcOperations sql, String payload, UUID actor) {
        var request = repository.decode(payload, CancelRequest.class);
        var stored = requireVersion(repository.load(sql, request.orderId(), true), request.version());
        boolean held = stored.order().holdsTable();
        stored.order().applySentChange(request.orderItemId(), request.decision(),
                SentItemChange.Reason.valueOf(request.reason()), null, request.replacement(), actor, request.reviewer());
        refreshDemoFee(stored.order());
        var saved = repository.save(sql, stored, request.version());
        for (var actual : request.decision().actuals()) {
            enqueueWaste(sql, request, actual.partId(), false, actual.used());
        }
        for (var part : request.decision().referenceOnly()) {
            enqueueWaste(sql, request, part, true, List.of());
        }
        if (held) {
            tableEvent(sql, saved, request.eventId());
        }
    }

    private record WasteEvent(String action, UUID eventId, UUID sourcePartId, UUID orderId,
            UUID orderItemId, UUID reviewer, String reason, boolean referenceOnly, List<SentItemChange.Usage> used) {}

    private void enqueueWaste(JdbcOperations sql, CancelRequest request, UUID part, boolean reference,
            List<SentItemChange.Usage> used) {
        UUID event = UUID.randomUUID();
        enqueue(sql, request.orderId(), request.eventId(), event, "INVENTORY",
                new WasteEvent("CANCELLATION_WASTE", event, part, request.orderId(), request.orderItemId(),
                        request.reviewer(), request.reason(), reference, used));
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
        requireNoSavedDiscount(stored.order());
        var scope = OrderScopeContext.require();
        boolean isManager =
                scope.role() == OrderScope.Role.MANAGER || scope.role() == OrderScope.Role.OWNER;
        boolean heldTable = stored.order().holdsTable();
        stored.order().cancelItem(itemId, input.reason(), scope.userId(), isManager);
        refreshDemoFee(stored.order());
        stored.order().closeIfAllItemsCancelled();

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
                            if (heldTable) {
                                tableEvent(sql, saved, null);
                            }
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
                                            input.reason(),
                                            "expectedPartIds",
                                            saved.order().batches().stream()
                                                    .flatMap(batch -> batch.parts().stream())
                                                    .filter(part -> itemId.equals(part.orderItemId()))
                                                    .map(Order.Part::partId)
                                                    .toList());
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

    private void requireTableActor(boolean cashierOnly) {
        var role = OrderScopeContext.require().role();
        if (role != OrderScope.Role.CASHIER && (cashierOnly || role != OrderScope.Role.WAITER)) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
    }

    private Order.OpenShift transferShift(Order order) {
        var shift = verifyOpenShift(order.shiftId(), order.tenantId(), order.branchId());
        if (shift.deviceId() != null && (!"ACTIVE".equals(shift.deviceStatus())
                || (OrderScopeContext.require().role() == OrderScope.Role.CASHIER
                        && !shift.deviceId().equals(dependencies.currentPos())))) {
            throw new OrderFailure(403, "ORIGINAL_COUNTER_REQUIRED");
        }
        return shift;
    }

    public Result moveTable(UUID id, int version, String key, MoveTableInput input) {
        requireTableActor(false);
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
        TableLines.check(stored.order(), true);
        transferShift(stored.order());
        String oldName = dependencies.transferTableName(oldTableId, false);
        String newName = dependencies.transferTableName(input.targetTableId(), true);
        stored.order().moveTable(input.targetTableId());

        return transactions.write(
                sql -> {
                    lockKey(sql, key);
                    var repeated = replay(sql, key, hash);
                    if (repeated != null) {
                        return repeated;
                    }
                    var scope = OrderScopeContext.require();

                    OrderShiftSeal.requireWritable(sql, stored.order().shiftId());
                    requireVersion(repository.load(sql, id, true), version);
                    TableReservations.claim(sql, input.targetTableId(), null);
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
                                    Instant.now(),
                                    BigDecimal.ZERO));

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

                    if (Boolean.TRUE.equals(sql.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM orders WHERE tenant_id=? AND branch_id=?"
                                    + " AND table_id=? AND holds_table)",
                            Boolean.class, scope.tenantId(), scope.branchId(), input.targetTableId()))) {
                        throw OrderFailure.conflict("TABLE_NOT_AVAILABLE");
                    }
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
                                    Instant.now(),
                                    saved.order().finalPayable()));

                    return recordTransfer(sql, key, hash, "MOVE_TABLE", stored.order().items(),
                            saved, saved, oldTableId, oldName, newName, saved);
                });
    }

    public Result merge(UUID id, int version, String key, MergeOrderInput input) {
        requireTableActor(true);
        return transfer(id, version, key, input, null, "MERGE");
    }

    public Result split(UUID id, int version, String key, SplitOrderInput input) {
        requireTableActor(true);
        return transfer(id, version, key, null, input, "SPLIT");
    }

    public Result moveItems(UUID id, int version, String key, SplitOrderInput input) {
        requireTableActor(false);
        return transfer(id, version, key, null, input, "MOVE_ITEMS");
    }

    private Result transfer(UUID id, int version, String key, MergeOrderInput merge,
            SplitOrderInput split, String kind) {
        var scope = OrderScopeContext.require();
        String digest = hash(kind + ":" + id + ":" + scope.userId() + ":" + version,
                merge == null ? split : merge);
        return concurrentReplay(key, digest, () -> {
            var prior = replay(key, digest);
            if (prior != null) {
                return prior;
            }
            boolean creating = merge == null;
            UUID targetId = creating ? split.newOrderId() : merge.targetOrderId();
            if (id.equals(targetId)) {
                throw OrderFailure.conflict("CANNOT_MERGE_SAME_ORDER");
            }
            var source = prepare(id, version);
            var order = source.order();
            TableLines.check(order, false);
            var existing = creating ? null : repository.get(targetId);
            if (existing != null) {
                TableLines.check(existing.order(), false);
                if (!order.shiftId().equals(existing.order().shiftId())) {
                    throw OrderFailure.conflict("DIFFERENT_SHIFT");
                }
            }
            UUID table = creating ? split.newTableId() : existing.order().tableId();
            if (table == null || table.equals(order.tableId())) {
                throw OrderFailure.conflict("DISTINCT_TABLE_REQUIRED");
            }
            var lines = TableLines.select(order, creating ? split.orderItemIds() : merge.orderItemIds(), creating);
            var shift = transferShift(order);
            var previous = dependencies.transferTableName(order.tableId(), false);
            var destination = dependencies.transferTableName(table, creating);
            return transactions.write(sql -> {
                lockKey(sql, key);
                var repeated = replay(sql, key, digest);
                if (repeated != null) {
                    return repeated;
                }
                OrderShiftSeal.requireWritable(sql, order.shiftId());
                if (creating) {
                    TableReservations.claim(sql, table, null);
                }
                if (!creating && targetId.compareTo(id) < 0) {
                    requireVersion(repository.load(sql, targetId, true), existing.version());
                }
                requireVersion(repository.load(sql, id, true), version);
                var target = creating
                        ? repository.create(new Order(targetId, scope.tenantId(), scope.branchId(),
                                shift, table, scope.userId(), now(), order.source(), Order.Type.DINE_IN))
                        : requireVersion(repository.load(sql, targetId, true), existing.version());
                var before = order.finalPayable().add(target.order().finalPayable());
                boolean empty = lines.size() == order.items().stream()
                        .filter(item -> item.status() != Order.Progress.CANCELLED).count();
                for (var item : lines) {
                    routeLine(sql, item, id, targetId, order.tableId(), table, previous, destination);
                }
                var left = TableLines.finish(sql, repository, source, empty);
                var right = TableLines.finish(sql, repository, target, false);
                if (before.compareTo(left.order().finalPayable().add(right.order().finalPayable())) != 0) {
                    throw OrderFailure.conflict("TRANSFER_TOTAL_CHANGED");
                }
                tableEvent(sql, left, null);
                tableEvent(sql, right, null);
                return recordTransfer(sql, key, digest, kind, lines, left, right,
                        order.tableId(), previous, destination, creating ? left : right);
            });
        });
    }

    private void routeLine(JdbcOperations sql, Order.Item item, UUID source, UUID target,
            UUID from, UUID to, String previous, String destination) {
        var route = TableLines.relocate(sql, item, source, target, from, to, previous, destination);
        if (route != null) {
            enqueue(sql, target, null, route.eventId(), "KITCHEN", route);
        }
    }

    private Result recordTransfer(JdbcOperations sql, String key, String digest, String kind,
            List<Order.Item> lines, Stored left, Stored right, UUID from,
            String previous, String destination, Stored response) {
        var scope = OrderScopeContext.require();
        var source = left.order().orderId();
        var target = right.order().orderId();
        var to = right.order().tableId();
        if (source.equals(target)) {
            for (var item : lines) {
                routeLine(sql, item, source, target, from, to, previous, destination);
            }
        }
        var audit = new TableLines.Action(kind, scope.userId(), source, target, from, to,
                lines.stream().map(Order.Item::orderItemId).toList());
        var result = new Result(View.of(response), null);
        sql.update(
                "INSERT INTO order_operations VALUES(?,?,?,?,?,?::jsonb,CURRENT_TIMESTAMP,?::jsonb)",
                scope.tenantId(), scope.branchId(), key, digest, result.order().orderId(),
                repository.encode(result), repository.encode(audit));
        return result;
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
            Instant occurredAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String manualQrRefundReference) {}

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
        return commit(prepared, expectedVersion, key, hash, batch, null);
    }

    private Result commit(
            Stored prepared, int expectedVersion, String key, String hash, Order.Batch batch,
            DiscountApprovals.Grant approval) {
        return commit(prepared, expectedVersion, key, hash, batch, approval, Map.of());
    }

    private Result commit(
            Stored prepared, int expectedVersion, String key, String hash, Order.Batch batch,
            DiscountApprovals.Grant approval, Map<UUID, String> modes) {
        return commit(prepared, expectedVersion, key, hash, batch, approval, modes, null);
    }

    private Result commit(
            Stored prepared, int expectedVersion, String key, String hash, Order.Batch batch,
            DiscountApprovals.Grant approval, Map<UUID, String> modes, String discardReason) {
        // Resolve once before the write transaction. A replay uses the stored event.
        String tableName = batch != null && prepared.order().tableId() != null
                ? dependencies.kitchenTableName(prepared.order().tableId()) : null;
        return transactions.write(
                sql -> {
                    lockKey(sql, key);
                    var repeated = replay(sql, key, hash);
                    if (repeated != null) {
                        return repeated;
                    }
                    if (approval != null) {
                        DiscountApprovals.consume(sql, approval);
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
                                                    orderCode, tableName,
                                                    modes.getOrDefault(parts.getFirst().prepAreaId(), "KDS"));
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
                                                            orderCode, legacy.serviceMode());
                                    enqueue(
                                            sql,
                                            prepared.order().orderId(),
                                            operationId,
                                            eventId,
                                            "KITCHEN",
                                            payload);
                                    scheduleDemoParts(sql, legacy);
                                });
                    }
                    return remember(sql, key, hash, new Result(View.of(saved), operationId), discardReason);
                });
    }

    private record PartCheck(String action, UUID eventId, UUID kitchenEventId, UUID sourcePartId,
            UUID orderItemId, UUID prepAreaId, UUID variantId, int quantity,
            List<UUID> optionItemIds, String trigger) {}

    // The fixture owner explicitly provisions a single required stage. No inferred mode or cutover.
    private void scheduleDemoParts(JdbcOperations sql, KitchenEvent ticket) {
        if (environment == null || !environment.acceptsProfiles(
                Profiles.of("local", "demo", "test"))) {
            if (!"KDS".equals(ticket.serviceMode())) {
                throw OrderFailure.conflict("INVALID_PREPARATION_MODE");
            }
            return;
        }
        var scope = OrderScopeContext.require();
        String mode = !"KDS".equals(ticket.serviceMode()) ? "NO_KDS"
                : environment.getProperty("order.demo.consumption." + scope.tenantId() + "."
                + scope.branchId() + "." + ticket.prepAreaId());
        if (mode == null) {
            return;
        }
        if (!List.of("KDS", "NO_KDS").contains(mode)) {
            throw new OrderFailure(503, "INVALID_PREPARATION_MODE");
        }
        for (var part : ticket.parts()) {
            var item = ticket.items().stream().filter(row -> row.orderItemId().equals(part.orderItemId()))
                    .findFirst().orElseThrow();
            var capture = part.references().capture();
            if (capture == null || !"COMPLETE".equals(capture.status())
                    || !ticket.prepAreaId().equals(part.prepAreaId()) || !ticket.ticketId().equals(part.ticketId())) {
                throw new OrderFailure(409, "PART_CONSUMPTION_UNVERIFIED");
            }
            var options = item.quote().options().stream().map(Order.Option::optionItemId).toList();
            part.references().requireV2(capture.requestId(), scope.tenantId(), scope.branchId(),
                    item.quote().variantId(), options);
            var event = UUID.randomUUID();
            enqueue(sql, ticket.orderId(), null, event, "INVENTORY",
                    new PartCheck("CHECK_PART", event, ticket.eventId(), part.partId(), item.orderItemId(),
                            part.prepAreaId(), item.quote().variantId(), part.quantity(), options,
                            "KDS".equals(mode) ? "DONE" : "SENT_WITHOUT_KDS"));
        }
    }

    public record TableEvent(
            UUID eventId,
            UUID tableId,
            UUID orderId,
            long claimEpoch,
            int orderVersion,
            String status,
            Instant occurredAt,
            BigDecimal currentAmount) {}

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
            String orderCode,
            String tableName, String serviceMode) {
        public KitchenEvent(
                UUID eventId,
                UUID orderId,
                UUID batchId,
                UUID ticketId,
                UUID prepAreaId,
                Instant committedAt,
                List<Order.Part> parts,
                List<Order.Item> items) {
            this(eventId, orderId, batchId, ticketId, prepAreaId, committedAt, parts, items, null, null, null, "KDS");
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
            String orderCode, String serviceMode) {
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
                    null, "KDS");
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
                        Instant.now(),
                        stored.order().holdsTable() ? stored.order().finalPayable() : BigDecimal.ZERO));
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
        if (outbox != null) {
            outbox.signalActivity();
        }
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
        return remember(sql, key, hash, result, null);
    }

    private Result remember(JdbcOperations sql, String key, String hash, Result result, String reason) {
        var scope = OrderScopeContext.require();
        sql.update(
                "INSERT INTO order_operations (tenant_id,branch_id,idempotency_key,request_hash,order_id,"
                        + "response,created_at,discarded_by,discard_reason) VALUES(?,?,?,?,?,?::jsonb,CURRENT_TIMESTAMP,?,?)",
                scope.tenantId(),
                scope.branchId(),
                key,
                hash,
                result.order().orderId(),
                repository.encode(result),
                reason == null ? null : scope.userId(),
                reason);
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

    private UUID requireOriginalPos(Order order, OrderScope scope) {
        var shift = verifyOpenShift(order.shiftId(), scope.tenantId(), scope.branchId());
        if (!"ACTIVE".equals(shift.deviceStatus()) || shift.deviceId() == null
                || !shift.deviceId().equals(dependencies.currentPos())) {
            throw new OrderFailure(403, "ORIGINAL_POS_REQUIRED");
        }
        return shift.deviceId();
    }

    private Order.OpenShift verifyOpenShift(UUID shiftId, UUID tenantId, UUID branchId) {
        var shift = dependencies.verifyShift(shiftId);
        if (!shiftId.equals(shift.shiftId())) {
            throw new OrderFailure(503, "INVALID_SHIFT_AUTHORITY");
        }
        shift.require(tenantId, branchId);
        return shift;
    }

    private void refreshDemoFee(Order order) {
        if (demoDiscountPolicy != null) {
            demoDiscountPolicy.refreshFee(order, now());
        }
    }

    private void requireNoSavedDiscount(Order order) {
        if (demoDiscountPolicy != null) {
            demoDiscountPolicy.requireNoSavedDiscount(order);
        }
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
