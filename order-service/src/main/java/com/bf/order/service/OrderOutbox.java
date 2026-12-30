package com.bf.order.service;

import com.bf.order.context.OrderJobExecutor;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.security.OrderScope;
import jakarta.annotation.PreDestroy;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Leased delivery outside the DB transaction. Redelivery always uses the committed payload. */
@Component
public class OrderOutbox {
    private final OrderTransactionExecutor transactions;
    private final OrderJobExecutor jobs;
    private final OrderDependencies dependencies;
    private final List<OrderScope> authorities;
    private final int maxAttempts;
    private final AtomicBoolean activity = new AtomicBoolean();
    private int quietTicks;
    private static final int ACTIVE_TICKS = 10;
    private static final int IDLE_INTERVAL = 5;

    private boolean idleBackoff;
    private final ExecutorService fastDispatchExecutor =
            Executors.newFixedThreadPool(
                    2,
                    r -> {
                        Thread t = new Thread(r, "order-outbox-fast-dispatch");
                        t.setDaemon(true);
                        return t;
                    });
    private OrderService orders;

    @Value("${order.outbox.idle-backoff:false}")
    void setIdleBackoff(boolean enabled) {
        idleBackoff = enabled;
    }

    @Autowired
    void connectOrders(@Lazy OrderService service) {
        orders = service;
    }

    public OrderOutbox(OrderTransactionExecutor transactions, OrderJobExecutor jobs, OrderDependencies dependencies,
                       @Value("${order.outbox.authorities:}") String authorities,
                       @Value("${order.outbox.max-attempts:8}") int maxAttempts) {
        this.transactions = transactions;
        this.jobs = jobs;
        this.dependencies = dependencies;
        if (maxAttempts < 1 || maxAttempts > 100) {
            throw new IllegalArgumentException("Invalid outbox retry bound");
        }
        this.maxAttempts = maxAttempts;
        this.authorities = Arrays.stream(authorities.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(s -> {
            String[] p = s.split(":", -1);
            if (p.length != 4) {
                throw new IllegalArgumentException("Outbox authority must be tenant:branch:actor:role");
            }
            var scope = new OrderScope(OrderScope.uuid(p[0]), OrderScope.uuid(p[1]), OrderScope.uuid(p[2]), OrderScope.Role.valueOf(p[3]));
            jobs.execute(scope, () -> null); // Explicit roster permission required at startup.
            return scope;
        }).toList();
    }

    public record Leased(UUID eventId, String target, String payload, UUID token, int attempts,
                         UUID actorId, OrderScope.Role actorRole) {}

    @Scheduled(fixedDelayString = "${order.outbox.poll-ms:1000}")
    public void poll() {
        if (idleBackoff && skipIdleTick()) {
            return;
        }
        for (var authority : authorities) {
            drainScope(authority);
        }
    }

    void signalActivity() {
        activity.set(true);
    }

    // Only the scheduler owns quietTicks. A producer can always wake the next tick.
    private boolean skipIdleTick() {
        if (activity.getAndSet(false)) {
            quietTicks = 0;
        }
        if (++quietTicks < ACTIVE_TICKS) {
            return false;
        }
        if (quietTicks > ACTIVE_TICKS && quietTicks < ACTIVE_TICKS + IDLE_INTERVAL) {
            return true;
        }
        quietTicks = 0;
        for (var scope : authorities) {
            if (jobs.execute(scope, () -> hasPending(scope))) {
                return false;
            }
        }
        quietTicks = ACTIVE_TICKS;
        return true;
    }

    /**
     * NFR-01: Immediate best-effort async dispatch right after commit so KDS receives tickets
     * without waiting for the 1s scheduled poll. Scheduled poll remains the durable retry net.
     */
    public void dispatchAsync(OrderScope scope) {
        if (scope == null || authorities.isEmpty()) {
            return;
        }
        fastDispatchExecutor.execute(
                () -> {
                    try {
                        drainScope(scope);
                    } catch (Exception ignored) {
                        // Scheduled poll will retry safely if immediate dispatch cannot run.
                    }
                });
    }

    private void drainScope(OrderScope scope) {
        jobs.execute(
                scope,
                () -> {
                    for (int i = 0; i < 20; i++) {
                        var leased = claim();
                        if (leased == null) {
                            break;
                        }
                        signalActivity();
                        deliver(leased);
                    }
                    return null;
                });
    }

    private boolean hasPending(OrderScope scope) {
        // A leased or deferred retry must keep its normal polling cadence.
        return transactions.read(sql -> sql.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM order_outbox
                WHERE tenant_id=? AND branch_id=? AND acknowledged_at IS NULL AND NOT quarantined)
                """, Boolean.class, scope.tenantId(), scope.branchId()));
    }

    @PreDestroy
    void shutdownFastDispatch() {
        fastDispatchExecutor.shutdownNow();
    }

    public Leased claim() {
        return transactions.write(sql -> {
            var scope = OrderScopeContext.require();
            UUID token = UUID.randomUUID();
            var rows = sql.query("""
                UPDATE order_outbox SET lease_until=CURRENT_TIMESTAMP+interval '60 seconds',lease_token=?,attempts=attempts+1
                WHERE tenant_id=? AND branch_id=? AND event_id=(
                    SELECT event_id FROM order_outbox pending WHERE tenant_id=? AND branch_id=?
                    AND (payload->>'action' IS DISTINCT FROM 'REFUND_WASTE' OR EXISTS (
                        SELECT 1 FROM order_outbox sale WHERE sale.tenant_id=pending.tenant_id
                        AND sale.branch_id=pending.branch_id AND sale.order_id=pending.order_id
                        AND sale.event_id=(pending.payload->>'consumptionEventId')::uuid
                        AND sale.target='INVENTORY' AND sale.payload->>'action'='CHECK_PART'
                        AND sale.payload->>'sourcePartId'=pending.payload->>'sourcePartId'
                        AND sale.acknowledged_at IS NOT NULL))
                    AND (payload->>'action' IS DISTINCT FROM 'CHECK_PART' OR EXISTS (
                        SELECT 1 FROM order_outbox sent WHERE sent.tenant_id=pending.tenant_id
                        AND sent.branch_id=pending.branch_id AND sent.order_id=pending.order_id
                        AND sent.event_id=(pending.payload->>'kitchenEventId')::uuid
                        AND sent.target='KITCHEN' AND sent.acknowledged_at IS NOT NULL))
                    AND acknowledged_at IS NULL AND NOT quarantined AND next_attempt_at<=CURRENT_TIMESTAMP
                    AND (lease_until IS NULL OR lease_until<CURRENT_TIMESTAMP)
                    ORDER BY created_at,event_id LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING event_id,target,
                    CASE WHEN payload->>'action'='CHECK_PART' THEN payload || jsonb_build_object(
                        'receivedAt',(SELECT sent.acknowledged_at FROM order_outbox sent
                        WHERE sent.event_id=(order_outbox.payload->>'kitchenEventId')::uuid
                        AND sent.tenant_id=order_outbox.tenant_id AND sent.branch_id=order_outbox.branch_id))
                    ELSE payload END,attempts,actor_id,actor_role
                    """, (rs, n) -> new Leased(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), token,
                    rs.getInt(4), rs.getObject(5, UUID.class), OrderScope.Role.valueOf(rs.getString(6))),
                    token, scope.tenantId(), scope.branchId(), scope.tenantId(), scope.branchId());
            return rows.isEmpty() ? null : rows.getFirst();
        });
    }

    public void deliver(Leased event) {
        var scope = OrderScopeContext.require();
        jobs.execute(new OrderScope(scope.tenantId(), scope.branchId(), event.actorId(), event.actorRole()), () -> {
            String error = null;
            try {
                dependencies.deliver(event.target(), event.payload());
            } catch (OrderFailure ex) {
                error = ex.code();
            }
            // Keep downstream table events under the original actor. A failed commit leaves the lease recoverable.
            return complete(event, error);
        });
    }

    public boolean complete(Leased event, String error) {
        return transactions.write(sql -> {
            var scope = OrderScopeContext.require();
            int changed;
            if (error == null) {
                changed = sql.update("""
                    UPDATE order_outbox SET acknowledged_at=CURRENT_TIMESTAMP,lease_until=NULL,lease_token=NULL,last_error=NULL
                    WHERE tenant_id=? AND branch_id=? AND event_id=? AND lease_token=? AND acknowledged_at IS NULL
                    """, scope.tenantId(), scope.branchId(), event.eventId(), event.token());
                if (changed == 1 && "KITCHEN".equals(event.target())) {
                    var requests = sql.query("""
                            SELECT payload::text,actor_id FROM order_outbox
                            WHERE tenant_id=? AND branch_id=? AND event_id=? AND payload->>'action'='CANCEL_REQUESTED'
                            """, (rs, n) -> Map.entry(rs.getString(1), rs.getObject(2, UUID.class)),
                            scope.tenantId(), scope.branchId(), event.eventId());
                    for (var row : requests) {
                        orders.finishCancellation(sql, row.getKey(), row.getValue());
                    }
                }
            } else {
                if ("PART_STILL_COOKING".equals(error) && "INVENTORY".equals(event.target())) {
                    return sql.update("""
                            UPDATE order_outbox SET lease_until=NULL,lease_token=NULL,attempts=attempts-1,
                                next_attempt_at=CURRENT_TIMESTAMP+interval '3 seconds'
                            WHERE tenant_id=? AND branch_id=? AND event_id=? AND lease_token=?
                            AND acknowledged_at IS NULL AND payload->>'action'='CHECK_PART'
                            """, scope.tenantId(), scope.branchId(), event.eventId(), event.token()) == 1;
                }
                String safeError = error.matches("[A-Z_]{1,64}") ? error : "DEPENDENCY_DELIVERY_FAILED";
                long seconds = Math.min(300, 1L << Math.min(event.attempts(), 8));
                changed = sql.update("""
                    UPDATE order_outbox SET lease_until=NULL,lease_token=NULL,last_error=?,quarantined=?,
                        next_attempt_at=CURRENT_TIMESTAMP+(? * interval '1 second')
                    WHERE tenant_id=? AND branch_id=? AND event_id=? AND lease_token=? AND acknowledged_at IS NULL
                    """, safeError,
                        event.attempts() >= maxAttempts || "PREPARATION_CHANGED".equals(safeError),
                        seconds, scope.tenantId(), scope.branchId(), event.eventId(), event.token());
            }
            return changed == 1;
        });
    }
}
