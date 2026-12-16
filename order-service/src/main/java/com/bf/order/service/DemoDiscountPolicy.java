package com.bf.order.service;

import com.bf.order.api.OrderApi.ApplyDiscountInput;
import com.bf.order.domain.ManualDiscountCalculator.AdjustmentInput;
import com.bf.order.domain.ManualDiscountCalculator.AdjustmentType;
import com.bf.order.domain.ManualDiscountCalculator.LineAdjustment;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.ServiceFeeCalculator.Mode;
import com.bf.order.domain.VatCalculator;
import com.bf.order.security.OrderScope;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** Server-side authorization for the explicitly opted-in demo and test financial policy. */
@Component
final class DemoDiscountPolicy {
    private static final String PREFIX = "order.demo-financial-policy.";
    private final Environment environment;

    DemoDiscountPolicy(Environment environment) {
        this.environment = environment;
    }

    void authorizeActor(OrderScope actor) {
        if (demoProfile()) {
            requirePolicy(actor);
            switch (actor.role()) {
                case CASHIER, MANAGER, OWNER -> { }
                default -> throw new OrderFailure(403, "DISCOUNT_NOT_ALLOWED");
            }
        }
    }

    void requireOptIn(OrderScope actor) {
        if (!demoProfile()) {
            throw new OrderFailure(403, "DISCOUNT_POLICY_DISABLED");
        }
        authorizeActor(actor);
    }

    void verify(OrderScope actor, Order order, ApplyDiscountInput input) {
        if (demoProfile() && exceedsCaps(actor, order, input, false)) {
            throw new OrderFailure(403, "DISCOUNT_APPROVAL_REQUIRED");
        }
    }

    void verifyForApproval(OrderScope actor, Order order, ApplyDiscountInput input) {
        if (!demoProfile() || (actor.role() != OrderScope.Role.CASHIER && actor.role() != OrderScope.Role.MANAGER)) {
            throw new OrderFailure(403, "DISCOUNT_APPROVAL_UNAVAILABLE");
        }
        if (!exceedsCaps(actor, order, input, false)) {
            throw OrderFailure.conflict("DISCOUNT_APPROVAL_NOT_REQUIRED");
        }
        if (exceedsCaps(actor, order, input, true)) {
            throw new OrderFailure(403, "DISCOUNT_ABOVE_ELIGIBLE_AMOUNT");
        }
    }

    private boolean exceedsCaps(OrderScope actor, Order order, ApplyDiscountInput input, boolean checkCeiling) {
        String prefix = requirePolicy(actor);
        if (order.serviceFee() != null && order.serviceFee().mode() != Mode.DISABLED
                && !configuredFee(order.serviceFee())) {
            throw new OrderFailure(403, "DEMO_FEE_AUTHORITY_UNAVAILABLE");
        }
        OrderScope.Role capRole = checkCeiling ? OrderScope.Role.OWNER : actor.role();
        var caps = switch (capRole) {
            case CASHIER -> cap(prefix + "cashier.", "10", "100000");
            case MANAGER -> cap(prefix + "manager.", "20", "500000");
            case OWNER -> new Cap(new BigDecimal("100"), null);
            default -> throw new OrderFailure(403, "DISCOUNT_NOT_ALLOWED");
        };

        var snapshot = VatCalculator.calculate(order.items().stream()
                .filter(item -> item.status() != Order.Progress.CANCELLED)
                .map(item -> new VatCalculator.Basis(
                        item.orderItemId(), item.quote().gross(item.quantity()), item.quote().vatRate()))
                .toList());
        Map<UUID, BigDecimal> targets = new HashMap<>();
        snapshot.groups().forEach(group -> group.lines().forEach(line -> targets.put(line.orderItemId(), line.net())));

        BigDecimal cumulative = BigDecimal.ZERO;
        boolean exceeds = false;
        List<LineAdjustment> lines = input.lineDiscounts() == null ? List.of() : input.lineDiscounts();
        for (var line : lines) {
            BigDecimal net = targets.get(line.orderItemId());
            if (net == null) {
                throw new OrderFailure(400, "UNKNOWN_ADJUSTMENT_TARGET");
            }
            BigDecimal requested = requested(net, line.adjustment());
            exceeds |= exceeds(caps, net, requested);
            cumulative = cumulative.add(requested);
        }
        if (input.orderDiscount() != null) {
            BigDecimal requested = requested(snapshot.net(), input.orderDiscount());
            exceeds |= exceeds(caps, snapshot.net(), requested);
            cumulative = cumulative.add(requested);
        }
        return exceeds || exceeds(caps, snapshot.net(), cumulative);
    }

    void requireNoSavedDiscount(Order order) {
        if (demoProfile() && (order.orderDiscount() != null || !order.lineDiscounts().isEmpty())) {
            throw OrderFailure.conflict("CLEAR_DISCOUNT_BEFORE_EDIT");
        }
    }

    private static final String FEE_VERSION = "DEMO_GROSS_AFTER_DISCOUNT_V1";

    void refreshFee(Order order, Instant now) {
        if (!demoProfile() || order.source() != Order.Source.POS) {
            return;
        }
        var saved = order.serviceFee();
        BigDecimal rate;
        if (saved != null) {
            if (!configuredFee(saved)) {
                return;
            }
            rate = saved.rate();
        } else {
            String prefix = PREFIX + "tenants." + order.tenantId() + ".";
            if (!"true".equals(environment.getProperty(prefix + "enabled"))) {
                return;
            }
            String type = order.orderType() == Order.Type.DINE_IN ? "dine-in" : "takeaway";
            String value = environment.getProperty(prefix + "fee." + type + ".percent");
            if (value == null) {
                return;
            }
            if (!value.matches("[0-9]{1,3}([.][0-9]{1,2})?")) {
                throw invalidPolicy();
            }
            rate = new BigDecimal(value);
            if (rate.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw invalidPolicy();
            }
            if (rate.signum() == 0) {
                return;
            }
        }
        order.applyServiceFee(Mode.ENABLED, FEE_VERSION, rate, "GROSS_AFTER_DISCOUNT", now);
    }

    private static boolean configuredFee(Order.ServiceFee fee) {
        return fee.mode() == Mode.ENABLED && FEE_VERSION.equals(fee.policyVersion())
                && "GROSS_AFTER_DISCOUNT".equals(fee.basisLabel());
    }

    void verifyFee(OrderScope actor) {
        if (demoProfile()) {
            requirePolicy(actor);
            throw new OrderFailure(403, "DEMO_FEE_AUTHORITY_UNAVAILABLE");
        }
    }

    private boolean demoProfile() {
        return environment.acceptsProfiles(Profiles.of("demo", "test"));
    }

    private String requirePolicy(OrderScope actor) {
        String prefix = PREFIX + "tenants." + actor.tenantId() + ".";
        String state = environment.getProperty(prefix + "enabled");
        if (state == null) {
            throw new OrderFailure(503, "DISCOUNT_POLICY_UNAVAILABLE");
        }
        if (state.equals("false")) {
            throw new OrderFailure(403, "DISCOUNT_POLICY_DISABLED");
        }
        if (!state.equals("true")) {
            throw invalidPolicy();
        }
        return prefix;
    }

    private Cap cap(String key, String percentDefault, String amountDefault) {
        try {
            BigDecimal percent = new BigDecimal(environment.getProperty(key + "percent", percentDefault));
            BigDecimal amount = new BigDecimal(environment.getProperty(key + "vnd", amountDefault));
            if (percent.signum() < 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0
                    || percent.stripTrailingZeros().scale() > 2) {
                throw invalidPolicy();
            }
            return new Cap(percent, VatCalculator.money(amount));
        } catch (NumberFormatException | OrderFailure ex) {
            throw invalidPolicy();
        }
    }

    private static BigDecimal requested(BigDecimal net, AdjustmentInput input) {
        if (input.type() == AdjustmentType.AMOUNT) {
            return input.requestedValue();
        }
        return net.multiply(input.requestedValue()).movePointLeft(2).setScale(0, RoundingMode.HALF_UP);
    }

    private static boolean exceeds(Cap cap, BigDecimal net, BigDecimal requested) {
        return requested.movePointRight(2).compareTo(net.multiply(cap.percent())) > 0
                || (cap.amount() != null && requested.compareTo(cap.amount()) > 0);
    }

    private static OrderFailure invalidPolicy() {
        return new OrderFailure(503, "DISCOUNT_POLICY_INVALID");
    }

    private record Cap(BigDecimal percent, BigDecimal amount) {}
}
