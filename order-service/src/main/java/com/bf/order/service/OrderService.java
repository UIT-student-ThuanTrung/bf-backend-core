package com.bf.order.service;

import com.bf.order.api.OrderApi.*;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.*;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.OrderRepository;
import com.bf.order.persistence.OrderRepository.Stored;
import com.bf.order.persistence.OrderTransactionExecutor;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Service;

@Service
public class OrderService {
    private final OrderRepository repository;
    private final OrderTransactionExecutor transactions;
    private final OrderDependencies dependencies;
    public OrderService(OrderRepository repository, OrderTransactionExecutor transactions, OrderDependencies dependencies) {
        this.repository = repository; this.transactions = transactions; this.dependencies = dependencies;
    }
    public View get(UUID id) { return View.of(repository.get(id)); }

    public Result create(String key, Create input) {
        if (input.effectiveType() == Order.Type.TAKEAWAY) requireTakeawayActor();
        return concurrentReplay(key, hash("CREATE", input), () -> createOnce(key, input));
    }
    private Result createOnce(String key, Create input) {
        String hash = hash("CREATE", input); var replay = replay(key, hash);
        if (replay != null) return replay;
        var scope = OrderScopeContext.require();
        if (input.effectiveType() == Order.Type.TAKEAWAY) requireTakeawayActor();
        if (input.effectiveType() == Order.Type.DINE_IN && input.tableId() == null
                || input.effectiveType() == Order.Type.TAKEAWAY && (input.tableId() != null || input.source() != Order.Source.POS))
            throw new OrderFailure(400, "INVALID_ORDER_TYPE_TABLE");
        var shift = dependencies.verifyShift(input.shiftId());
        if (!input.shiftId().equals(shift.shiftId())) throw new OrderFailure(503, "INVALID_SHIFT_AUTHORITY");
        shift.require(scope.tenantId(), scope.branchId());
        TakeawayPolicy policy;
        if (input.effectiveType() == Order.Type.DINE_IN) { dependencies.verifyTable(input.tableId()); policy = null; }
        else { policy = dependencies.takeawayPolicy(); policy.queueContext(scope.tenantId(), scope.branchId(), Instant.now()); }
        var order = new Order(input.orderId(), scope.tenantId(), scope.branchId(), shift, input.tableId(), scope.userId(), now(), input.source(), input.effectiveType());
        return transactions.write(sql -> {
            lockKey(sql, key); var repeated = replay(sql, key, hash);
            if (repeated != null) return repeated;
            var stored = repository.create(order, policy);
            tableEvent(sql, stored, null);
            return remember(sql, key, hash, new Result(View.of(stored), null));
        });
    }

    public Result add(UUID id, int version, String key, ItemInput input) {
        authorizeMutation(id);
        return concurrentReplay(key, hash("ADD:" + id, input), () -> addOnce(id, version, key, input));
    }
    private Result addOnce(UUID id, int version, String key, ItemInput input) {
        String hash = hash("ADD:" + id, input); var replay = replay(key, hash);
        if (replay != null) return replay;
        var stored = prepare(id, version);
        // Validate financial mutability before making an external request.
        if (stored.order().status() != Order.Status.DRAFT && stored.order().status() != Order.Status.PENDING)
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED");
        validateOptions(input);
        var quote = dependencies.quote(input);
        stored.order().add(new Order.Item(UUID.randomUUID(), quote, input.quantity(), input.note(), Order.Progress.DRAFT,
                OrderScopeContext.require().userId(), now()));
        return commit(stored, version, key, hash, null);
    }
    public Result replace(UUID id, UUID itemId, int version, String key, ItemInput input) {
        authorizeMutation(id);
        return concurrentReplay(key, hash("REPLACE:" + id + ":" + itemId, input), () -> replaceOnce(id, itemId, version, key, input));
    }
    private Result replaceOnce(UUID id, UUID itemId, int version, String key, ItemInput input) {
        String hash = hash("REPLACE:" + id + ":" + itemId, input); var replay = replay(key, hash);
        if (replay != null) return replay;
        var stored = prepare(id, version); validateOptions(input);
        var item = stored.order().items().stream().filter(i -> i.orderItemId().equals(itemId)).findFirst()
                .orElseThrow(() -> new OrderFailure(404, "RESOURCE_NOT_FOUND"));
        if (stored.order().status() != Order.Status.DRAFT && stored.order().status() != Order.Status.PENDING)
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED");
        if (item.status() != Order.Progress.DRAFT) throw OrderFailure.conflict("SENT_ITEM_IMMUTABLE");
        stored.order().replace(new Order.Item(itemId, dependencies.quote(input), input.quantity(), input.note(),
                Order.Progress.DRAFT, item.createdBy(), item.createdAt()));
        return commit(stored, version, key, hash, null);
    }
    public Result remove(UUID id, UUID itemId, int version, String key) {
        authorizeMutation(id);
        return concurrentReplay(key, hash("REMOVE:" + id, itemId), () -> removeOnce(id, itemId, version, key));
    }
    private Result removeOnce(UUID id, UUID itemId, int version, String key) {
        String hash = hash("REMOVE:" + id, itemId); var replay = replay(key, hash);
        if (replay != null) return replay;
        var stored = prepare(id, version); stored.order().remove(itemId);
        return commit(stored, version, key, hash, null);
    }
    public Result discard(UUID id, int version, String key) {
        authorizeMutation(id);
        return concurrentReplay(key, hash("DISCARD", id), () -> discardOnce(id, version, key));
    }
    private Result discardOnce(UUID id, int version, String key) {
        String hash = hash("DISCARD", id); var replay = replay(key, hash);
        if (replay != null) return replay;
        var stored = prepare(id, version); stored.order().discardDraft();
        return commit(stored, version, key, hash, null);
    }
    public Result send(UUID id, int version, String key, Send input) {
        authorizeMutation(id);
        return concurrentReplay(key, hash("SEND:" + id, input), () -> sendOnce(id, version, key, input));
    }
    private Result sendOnce(UUID id, int version, String key, Send input) {
        String hash = hash("SEND:" + id, input); var replay = replay(key, hash);
        if (replay != null) return replay;
        if (new HashSet<>(input.orderItemIds()).size() != input.orderItemIds().size())
            throw new OrderFailure(400, "DUPLICATE_ORDER_ITEM");
        var stored = prepare(id, version);
        var shift = dependencies.verifyShift(stored.order().shiftId());
        if (!stored.order().shiftId().equals(shift.shiftId())) throw new OrderFailure(503, "INVALID_SHIFT_AUTHORITY");
        shift.require(stored.order().tenantId(), stored.order().branchId());
        var quotes = new HashMap<UUID, Order.Quote>(); var references = new HashMap<UUID, RecipeReferenceSet>();
        for (UUID itemId : input.orderItemIds()) {
            var item = stored.order().items().stream().filter(i -> i.orderItemId().equals(itemId)).findFirst()
                    .orElseThrow(() -> new OrderFailure(404, "RESOURCE_NOT_FOUND"));
            if (item.status() != Order.Progress.DRAFT) throw OrderFailure.conflict("ITEM_ALREADY_SENT");
            var quote = dependencies.quote(new ItemInput(item.quote().variantId(), item.quantity(),
                    item.quote().options().stream().map(Order.Option::optionItemId).toList(), item.note()));
            quotes.put(itemId, quote); references.put(itemId, dependencies.references(item));
        }
        var batch = stored.order().send(UUID.randomUUID(), new HashSet<>(input.orderItemIds()), quotes, references, now());
        return commit(stored, version, key, hash, batch);
    }
    public Operation operation(UUID id, UUID operationId) {
        return transactions.read(sql -> {
            repository.load(sql, id, false);
            var scope = OrderScopeContext.require();
            Integer exists = sql.queryForObject("SELECT count(*) FROM order_send_batches WHERE tenant_id=? AND branch_id=? AND order_id=? AND batch_id=?",
                    Integer.class, scope.tenantId(), scope.branchId(), id, operationId);
            if (exists == null || exists != 1) throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
            var deliveries = sql.query("SELECT event_id,target,acknowledged_at,attempts,last_error,quarantined FROM order_outbox WHERE tenant_id=? AND branch_id=? AND order_id=? AND operation_id=? ORDER BY target,event_id",
                    (rs, n) -> new Delivery(rs.getObject(1, UUID.class), rs.getString(2), rs.getTimestamp(3) != null,
                            rs.getInt(4), rs.getString(5), rs.getBoolean(6)), scope.tenantId(), scope.branchId(), id, operationId);
            return new Operation(operationId, id, !deliveries.isEmpty() && deliveries.stream().allMatch(Delivery::acknowledged)
                    ? "ACKNOWLEDGED" : deliveries.stream().anyMatch(Delivery::quarantined) ? "ATTENTION_REQUIRED" : "PENDING", deliveries);
        });
    }
    private Stored prepare(UUID id, int version) {
        var stored = repository.get(id);
        if (stored.order().orderType() == Order.Type.TAKEAWAY) requireTakeawayActor();
        if (stored.version() != version) throw new OrderFailure(412, "STALE_ORDER_VERSION");
        return stored;
    }
    private Result commit(Stored prepared, int expectedVersion, String key, String hash, Order.Batch batch) {
        return transactions.write(sql -> {
            lockKey(sql, key); var repeated = replay(sql, key, hash);
            if (repeated != null) return repeated;
            var saved = repository.save(sql, prepared, expectedVersion);
            UUID operationId = batch == null ? null : batch.batchId();
            tableEvent(sql, saved, operationId);
            if (batch != null) {
                var grouped = batch.parts().stream().collect(java.util.stream.Collectors.groupingBy(Order.Part::ticketId));
                grouped.forEach((ticket, parts) -> {
                    UUID eventId = ticket;
                    var itemIds = parts.stream().map(Order.Part::orderItemId).collect(java.util.stream.Collectors.toSet());
                    var legacy = new KitchenEvent(eventId, prepared.order().orderId(), batch.batchId(), ticket,
                            parts.getFirst().prepAreaId(), batch.committedAt(), parts,
                            prepared.order().items().stream().filter(i -> itemIds.contains(i.orderItemId())).toList());
                    Object payload = prepared.order().orderType() == Order.Type.DINE_IN ? legacy
                            : new TakeawayKitchenEvent(2, legacy.eventId(), legacy.orderId(), legacy.batchId(), legacy.ticketId(),
                                legacy.prepAreaId(), legacy.committedAt(), legacy.parts(), legacy.items(),
                                Order.Type.TAKEAWAY, prepared.order().queueNo(), prepared.order().queueContext().businessDate());
                    enqueue(sql, prepared.order().orderId(), operationId, eventId, "KITCHEN", payload);
                });
            }
            return remember(sql, key, hash, new Result(View.of(saved), operationId));
        });
    }
    public record TableEvent(UUID eventId, UUID tableId, UUID orderId, long claimEpoch, int orderVersion,
                             String status, Instant occurredAt) {}
    public record KitchenEvent(UUID eventId, UUID orderId, UUID batchId, UUID ticketId, UUID prepAreaId,
                               Instant committedAt, List<Order.Part> parts, List<Order.Item> items) {}
    public record TakeawayKitchenEvent(int schemaVersion, UUID eventId, UUID orderId, UUID batchId, UUID ticketId,
            UUID prepAreaId, Instant committedAt, List<Order.Part> parts, List<Order.Item> items,
            Order.Type orderType, String queueNo, java.time.LocalDate businessDate) {}
    private void tableEvent(JdbcOperations sql, Stored stored, UUID operationId) {
        if (stored.order().orderType() == Order.Type.TAKEAWAY) return;
        UUID event = UUID.randomUUID();
        enqueue(sql, stored.order().orderId(), operationId, event, "TABLE", new TableEvent(event, stored.order().tableId(),
                stored.order().orderId(), stored.claimEpoch(), stored.version(), stored.order().holdsTable() ? "OCCUPIED" : "AVAILABLE", Instant.now()));
    }
    private void enqueue(JdbcOperations sql, UUID id, UUID operationId, UUID eventId, String target, Object payload) {
        var scope = OrderScopeContext.require();
        sql.update("INSERT INTO order_outbox(event_id,tenant_id,branch_id,order_id,operation_id,target,payload,actor_id,actor_role,created_at) VALUES(?,?,?,?,?,?,?::jsonb,?,?,CURRENT_TIMESTAMP)",
                eventId, scope.tenantId(), scope.branchId(), id, operationId, target, repository.encode(payload), scope.userId(), scope.role().name());
    }
    private Result replay(String key, String hash) {
        if (key == null || !key.matches("[!-~]{1,64}")) throw new OrderFailure(400, "INVALID_IDEMPOTENCY_KEY");
        return transactions.read(sql -> replay(sql, key, hash));
    }
    private Result replay(JdbcOperations sql, String key, String hash) {
        var scope = OrderScopeContext.require();
        var rows = sql.query("SELECT request_hash,response FROM order_operations WHERE tenant_id=? AND branch_id=? AND idempotency_key=?",
                (rs, n) -> {
                    if (!hash.equals(rs.getString(1))) throw OrderFailure.conflict("IDEMPOTENCY_PAYLOAD_MISMATCH");
                    return repository.decode(rs.getString(2), Result.class);
                }, scope.tenantId(), scope.branchId(), key);
        return rows.isEmpty() ? null : rows.getFirst();
    }
    private void lockKey(JdbcOperations sql, String key) {
        var scope = OrderScopeContext.require();
        sql.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", Object.class,
                scope.tenantId() + ":" + scope.branchId() + ":" + key);
    }
    private Result remember(JdbcOperations sql, String key, String hash, Result result) {
        var scope = OrderScopeContext.require();
        sql.update("INSERT INTO order_operations VALUES(?,?,?,?,?,?::jsonb,CURRENT_TIMESTAMP)",
                scope.tenantId(), scope.branchId(), key, hash, result.order().orderId(), repository.encode(result));
        return result;
    }
    private String hash(String action, Object value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                (action + "\n" + repository.encode(value)).getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private void validateOptions(ItemInput input) {
        if (new HashSet<>(input.optionItemIds()).size() != input.optionItemIds().size())
            throw new OrderFailure(400, "DUPLICATE_OPTION");
    }
    private Result concurrentReplay(String key, String hash, java.util.function.Supplier<Result> action) {
        try { return action.get(); }
        catch (OrderFailure failure) {
            // A concurrent retry may have committed while this request was preparing or contacting an owner.
            // The committed binding wins even if that made this request stale or its owner unavailable.
            var repeated = replay(key, hash);
            if (repeated != null) return repeated;
            throw failure;
        }
    }
    private void requireTakeawayActor() {
        if (OrderScopeContext.require().role() != com.bf.order.security.OrderScope.Role.CASHIER)
            throw new OrderFailure(403, "FORBIDDEN");
    }
    private void authorizeMutation(UUID id) {
        if (repository.get(id).order().orderType() == Order.Type.TAKEAWAY) requireTakeawayActor();
    }
    private static Instant now() { return Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS); }
}
