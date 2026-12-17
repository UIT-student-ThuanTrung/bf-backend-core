package com.bf.order.service;

import com.bf.order.api.GuestTableApi.GuestDish;
import com.bf.order.api.GuestTableApi.GuestInvitation;
import com.bf.order.api.GuestTableApi.GuestLine;
import com.bf.order.api.GuestTableApi.GuestMenu;
import com.bf.order.api.GuestTableApi.GuestRequest;
import com.bf.order.api.GuestTableApi.GuestView;
import com.bf.order.api.OrderApi.Create;
import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.api.OrderApi.Send;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.security.OrderScope;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class GuestTableService {
    private final OrderService orders;
    private final OrderDependencies dependencies;
    private final VietQrPaymentService payments;
    private final Map<UUID, Visit> visits = new ConcurrentHashMap<>();

    public GuestTableService(OrderService orders, OrderDependencies dependencies, VietQrPaymentService payments) {
        this.orders = orders;
        this.dependencies = dependencies;
        this.payments = payments;
    }

    private static final class Visit {
        final OrderScope owner;
        final GuestMenu menu;
        final String table;
        final UUID id = UUID.randomUUID();
        final String createKey = UUID.randomUUID().toString();
        final String sendKey = UUID.randomUUID().toString();
        final String qrKey = UUID.randomUUID().toString();
        final Instant deadline = Instant.now().plusSeconds(300);
        UUID device;
        List<GuestLine> lines;
        List<String> keys;
        BigDecimal expected;
        long window;
        int requests;
        boolean submitted;
        boolean wantsQr;
        String reference;
        String qr;
        Long total;
        String state = "MENU";

        Visit(OrderScope owner, GuestMenu menu, String table) {
            this.owner = owner;
            this.menu = menu;
            this.table = table;
        }

        GuestView view() {
            return new GuestView(table, lines == null ? menu.dishes() : List.of(), state, total, qr, deadline);
        }
    }

    public GuestInvitation open(GuestMenu menu) {
        var owner = OrderScopeContext.require();
        if (owner.role() != OrderScope.Role.CASHIER) {
            throw new OrderFailure(403, "CASHIER_REQUIRED");
        }
        var shift = dependencies.verifyShift(menu.shiftId());
        shift.require(owner.tenantId(), owner.branchId());
        if (!shift.shiftId().equals(menu.shiftId()) || shift.deviceId() == null
                || !"ACTIVE".equals(shift.deviceStatus()) || !shift.deviceId().equals(dependencies.currentPos())) {
            throw new OrderFailure(403, "ACTIVE_ORIGINAL_COUNTER_REQUIRED");
        }
        var table = dependencies.transferTableName(menu.tableId(), true);
        var visit = new Visit(owner, menu, table);
        var token = UUID.randomUUID();
        synchronized (visits) {
            visits.values().removeIf(v -> !v.deadline.isAfter(Instant.now()));
            if (visits.size() >= 500) {
                throw new OrderFailure(429, "GUEST_CAPACITY");
            }
            if (visits.values().stream().anyMatch(v -> v.owner.sameBranch(owner)
                    && v.menu.tableId().equals(menu.tableId()))) {
                throw OrderFailure.conflict("TABLE_INVITE_ACTIVE");
            }
            visits.put(token, visit);
        }
        return new GuestInvitation(token, visit.id, visit.deadline);
    }

    private static BigDecimal price(GuestMenu menu, GuestLine line) {
        GuestDish dish = menu.dishes().stream().filter(d -> d.variant().equals(line.variant()))
                .findFirst().orElseThrow(() -> new OrderFailure(400, "ITEM_UNAVAILABLE"));
        var remaining = new HashSet<>(line.options());
        if (remaining.size() != line.options().size()) {
            throw new OrderFailure(400, "DUPLICATE_OPTION");
        }
        var amount = BigDecimal.valueOf(dish.price());
        for (var group : dish.groups()) {
            int count = 0;
            for (var option : group.options()) {
                if (remaining.remove(option.id())) {
                    count++;
                    amount = amount.add(BigDecimal.valueOf(option.delta()));
                }
            }
            if (count < group.minimum() || count > group.maximum()) {
                throw new OrderFailure(400, "INVALID_GUEST_SELECTION");
            }
        }
        if (!remaining.isEmpty() || amount.signum() <= 0) {
            throw new OrderFailure(400, "INVALID_GUEST_SELECTION");
        }
        return amount.multiply(BigDecimal.valueOf(line.quantity()));
    }

    public GuestView visit(GuestRequest input) {
        var v = visits.get(input.invite());
        if (v == null || !v.deadline.isAfter(Instant.now())) {
            throw new OrderFailure(404, "INVITE_EXPIRED");
        }
        synchronized (v) {
            if (!v.deadline.isAfter(Instant.now())) {
                throw new OrderFailure(404, "INVITE_EXPIRED");
            }
            if (v.device != null && !v.device.equals(input.device())) {
                throw new OrderFailure(403, "INVITE_IN_USE");
            }
            long now = Instant.now().getEpochSecond();
            if (now - v.window >= 60) {
                v.window = now;
                v.requests = 0;
            }
            if (++v.requests > 30) {
                throw new OrderFailure(429, "GUEST_RATE_LIMIT");
            }
            v.device = input.device();
            if (input.lines() != null) {
                if (v.lines != null && !v.lines.equals(input.lines())) {
                    throw OrderFailure.conflict("ORDER_ALREADY_SUBMITTED");
                }
                if (v.lines == null) {
                    v.expected = input.lines().stream().map(l -> price(v.menu, l))
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    v.lines = List.copyOf(input.lines());
                    v.keys = v.lines.stream().map(l -> UUID.randomUUID().toString()).toList();
                    v.state = "WAITING";
                }
            }
            if (input.requestQr() && v.submitted) {
                v.wantsQr = true;
            }
            return v.view();
        }
    }

    // Only a live, authenticated counter can commit a selection. The guest has no staff credentials.
    public GuestView accept(UUID id) {
        var who = OrderScopeContext.require();
        var v = visits.values().stream().filter(x -> x.id.equals(id) && x.owner.equals(who))
                .findFirst().orElseThrow(() -> new OrderFailure(404, "INVITE_NOT_FOUND"));
        synchronized (v) {
            if (!v.deadline.isAfter(Instant.now())) {
                throw new OrderFailure(404, "INVITE_EXPIRED");
            }
            if (v.lines == null || "REVIEW".equals(v.state) || "PAID".equals(v.state)) {
                return v.view();
            }
            try {
                if (!v.submitted) {
                    submit(v);
                }
                var current = orders.get(id);
                if (!v.menu.tableId().equals(current.tableId()) || !v.menu.shiftId().equals(current.shiftId())
                        || !v.owner.userId().equals(current.createdBy())
                        || current.finalPayable().compareTo(v.expected) != 0) {
                    throw OrderFailure.conflict("ORDER_CHANGED");
                }
                if (current.status() == Order.Status.PAID) {
                    v.state = "PAID";
                    v.qr = null;
                } else if (current.status() != Order.Status.PENDING) {
                    throw OrderFailure.conflict("ORDER_CHANGED");
                } else if (v.wantsQr) {
                    var payment = v.reference == null ? payments.create(id, v.qrKey) : payments.get(id, v.reference);
                    v.reference = payment.reference();
                    if (!"PENDING".equals(payment.status()) || payment.amount() != v.total.longValue()) {
                        throw OrderFailure.conflict("PAYMENT_REVIEW");
                    }
                    v.qr = payment.qrCode();
                }
            } catch (OrderFailure failure) {
                if (failure.status() >= 500 || failure.status() == 429) {
                    throw failure;
                }
                v.qr = null;
                v.state = "REVIEW";
            }
            return v.view();
        }
    }

    private void submit(Visit v) {
        var order = orders.create(v.createKey,
                new Create(v.id, v.menu.shiftId(), v.menu.tableId(), Order.Source.POS)).order();
        for (int i = 0; i < v.lines.size(); i++) {
            var line = v.lines.get(i);
            order = orders.add(v.id, order.version(), v.keys.get(i),
                    new ItemInput(line.variant(), line.quantity(), line.options(), null)).order();
        }
        if (order.finalPayable().compareTo(v.expected) != 0) {
            throw OrderFailure.conflict("PRICE_CHANGED");
        }
        var ids = order.items().stream().map(Order.Item::orderItemId).toList();
        var sent = orders.send(v.id, order.version(), v.sendKey, new Send(ids)).order();
        v.total = sent.finalPayable().longValueExact();
        v.submitted = true;
        v.state = "SENT";
    }
}
