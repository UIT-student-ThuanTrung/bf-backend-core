package com.bf.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bf.order.api.OrderApi.ApplyDiscountInput;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.ManualDiscountCalculator.AdjustmentInput;
import com.bf.order.domain.ManualDiscountCalculator.AdjustmentType;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.OrderRepository;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.security.OrderScope;
import com.bf.order.security.OrderScope.Role;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class DemoDiscountPolicyTest {
    private final UUID tenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final MockEnvironment environment = new MockEnvironment();
    private final OrderRepository repository = mock(OrderRepository.class);
    private final OrderTransactionExecutor transactions = mock(OrderTransactionExecutor.class);
    private final OrderDependencies dependencies = mock(OrderDependencies.class);
    private final OrderService service = new OrderService(
            repository, transactions, dependencies, null, new DemoDiscountPolicy(environment));
    private Order order;

    @BeforeEach
    void prepareOrder() {
        environment.setActiveProfiles("demo");
        var now = Instant.parse("2026-11-20T10:00:00Z");
        order = new Order(orderId, tenant, branch, new Order.OpenShift(UUID.randomUUID(), tenant, branch, "OPEN"),
                UUID.randomUUID(), actor, now, Order.Source.POS);
        var quote = new Order.Quote(UUID.randomUUID(), new BigDecimal("1100000"), new BigDecimal("10"),
                UUID.randomUUID(), "q1", now, List.of());
        order.add(new Order.Item(UUID.randomUUID(), quote, 1, null, Order.Progress.DRAFT, actor, now));
        when(repository.get(orderId)).thenReturn(new OrderRepository.Stored(order, 1, 0));
    }

    @Test
    void permitsBothCapsAtBoundaryAndUsesCommittedQuote() {
        set("enabled", "true");
        apply(Role.CASHIER, "100000");
        assertThat(order.orderDiscount().appliedAmount()).isEqualByComparingTo("100000");
        assertThat(order.orderDiscount().reason()).isEqualTo("MANUAL_ADJUSTMENT");
        assertThat(order.orderDiscount().createdBy()).isEqualTo(actor);
        verify(transactions).write(any());
    }

    @Test
    void failsClosedForMissingDisabledInvalidOrWrongActorPolicy() {
        expectDenied(Role.CASHIER, "10000", "DISCOUNT_POLICY_UNAVAILABLE");
        set("enabled", "false");
        expectDenied(Role.CASHIER, "10000", "DISCOUNT_POLICY_DISABLED");
        set("enabled", "invalid");
        expectDenied(Role.CASHIER, "10000", "DISCOUNT_POLICY_INVALID");
        set("enabled", "true");
        expectDenied(Role.WAITER, "10000", "DISCOUNT_NOT_ALLOWED");
        set("cashier.percent", "not-a-percentage");
        expectDenied(Role.CASHIER, "10000", "DISCOUNT_POLICY_INVALID");
    }

    @Test
    void requiresApprovalIfEitherCapFails() {
        set("enabled", "true");
        expectDenied(Role.CASHIER, "100001", "DISCOUNT_APPROVAL_REQUIRED");
        set("cashier.percent", "20");
        expectDenied(Role.CASHIER, "100001", "DISCOUNT_APPROVAL_REQUIRED");
        set("cashier.percent", "10");
        set("cashier.vnd", "200000");
        expectDenied(Role.CASHIER, "100001", "DISCOUNT_APPROVAL_REQUIRED");
        expectDenied(Role.MANAGER, "200001", "DISCOUNT_APPROVAL_REQUIRED");
        expectDenied(Role.OWNER, "1000001", "DISCOUNT_APPROVAL_REQUIRED");
    }

    @Test
    void requiresClearingSavedDiscountBeforeEditingTheOrderBasis() {
        set("enabled", "true");
        apply(Role.CASHIER, "10000");
        var scope = new OrderScope(tenant, branch, actor, Role.CASHIER);
        UUID item = order.items().getFirst().orderItemId();
        assertThatThrownBy(() -> OrderScopeContext.call(
                        scope, () -> service.remove(orderId, item, 1, "remove-item")))
                .isInstanceOfSatisfying(OrderFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo("CLEAR_DISCOUNT_BEFORE_EDIT"));
        assertThat(order.items()).hasSize(1);
        verify(transactions).write(any());
    }

    @Test
    void demoEndpointRequiresAnOptedInTenantAndAnActiveOriginalPos() {
        set("enabled", "true");
        var cashier = new OrderScope(tenant, branch, actor, Role.CASHIER);
        var input = new ApplyDiscountInput(
                new AdjustmentInput(AdjustmentType.AMOUNT, new BigDecimal("100000"), "MANUAL_ADJUSTMENT"), List.of());
        var device = UUID.randomUUID();
        when(dependencies.verifyShift(order.shiftId())).thenReturn(
                new Order.OpenShift(order.shiftId(), tenant, branch, "OPEN", device, "ACTIVE"));
        when(dependencies.currentPos()).thenReturn(UUID.randomUUID());
        boolean availableOnWrongPos = OrderScopeContext.call(cashier, () -> service.demoDiscountsAvailable(orderId));
        assertThat(availableOnWrongPos).isFalse();
        assertThatThrownBy(() -> OrderScopeContext.call(
                cashier, () -> service.applyDemoDiscounts(orderId, 1, "demo", input)))
                .hasMessage("ORIGINAL_POS_REQUIRED");

        when(dependencies.currentPos()).thenReturn(device);
        environment.setActiveProfiles("production");
        boolean availableInProduction = OrderScopeContext.call(cashier, () -> service.demoDiscountsAvailable(orderId));
        assertThat(availableInProduction).isFalse();
        assertThatThrownBy(() -> OrderScopeContext.call(
                cashier, () -> service.applyDemoDiscounts(orderId, 1, "demo", input)))
                .hasMessage("DISCOUNT_POLICY_DISABLED");
        assertThat(order.orderDiscount()).isNull();
        verify(transactions, never()).write(any());

        environment.setActiveProfiles("demo");
        boolean availableInDemo = OrderScopeContext.call(cashier, () -> service.demoDiscountsAvailable(orderId));
        assertThat(availableInDemo).isTrue();
        OrderScopeContext.call(cashier, () -> service.applyDemoDiscounts(orderId, 1, "demo", input));
        assertThat(order.orderDiscount().appliedAmount()).isEqualByComparingTo("100000");
        verify(transactions).write(any());
    }

    @Test
    void configuresFeesPerTypeAndKeepsTheSavedRateAcrossEditsAndDiscounts() {
        var policy = new DemoDiscountPolicy(environment);
        var now = Instant.parse("2026-11-20T10:00:00Z");
        set("fee.dine-in.percent", "5");
        policy.refreshFee(order, now);
        assertThat(order.serviceFee()).isNull();
        set("enabled", "true");
        policy.refreshFee(order, now);
        assertThat(order.finalPayable()).isEqualByComparingTo("1155000");
        set("fee.dine-in.percent", "7");
        apply(Role.CASHIER, "100000");
        assertThat(order.serviceFee().amount()).isEqualByComparingTo("50000");
        assertThat(order.finalPayable()).isEqualByComparingTo("1050000");

        var takeaway = new Order(UUID.randomUUID(), tenant, branch,
                new Order.OpenShift(UUID.randomUUID(), tenant, branch, "OPEN"),
                null, actor, now, Order.Source.POS, Order.Type.TAKEAWAY);
        var item = order.items().iterator().next();
        takeaway.add(item);
        policy.refreshFee(takeaway, now);
        assertThat(takeaway.serviceFee()).isNull();
        set("fee.takeaway.percent", "2.50");
        policy.refreshFee(takeaway, now);
        assertThat(takeaway.finalPayable()).isEqualByComparingTo("1127500");
        takeaway.remove(item.orderItemId());
        policy.refreshFee(takeaway, now);
        assertThat(takeaway.finalPayable()).isZero();
        takeaway.add(item);
        policy.refreshFee(takeaway, now);
        assertThat(takeaway.serviceFee().amount()).isEqualByComparingTo("27500");
        takeaway.cancelItem(item.orderItemId(), "Customer cancelled", actor, false);
        policy.refreshFee(takeaway, now);
        assertThat(takeaway.finalPayable()).isZero();
    }

    @Test
    void rejectsInvalidRatesAndIgnoresDemoConfigurationInProduction() {
        set("enabled", "true");
        var policy = new DemoDiscountPolicy(environment);
        for (var value : List.of("101", "-1", "0.123", "NaN")) {
            set("fee.dine-in.percent", value);
            assertThatThrownBy(() -> policy.refreshFee(order, Instant.now())).hasMessage("DISCOUNT_POLICY_INVALID");
        }
        environment.setActiveProfiles("production");
        set("fee.dine-in.percent", "5");
        policy.refreshFee(order, Instant.now());
        assertThat(order.serviceFee()).isNull();
    }

    private void set(String name, String value) {
        environment.setProperty("order.demo-financial-policy.tenants." + tenant + "." + name, value);
    }

    private void apply(Role role, String amount) {
        var scope = new OrderScope(tenant, branch, actor, role);
        var input = new ApplyDiscountInput(
                new AdjustmentInput(AdjustmentType.AMOUNT, new BigDecimal(amount), "MANUAL_ADJUSTMENT"), List.of());
        OrderScopeContext.call(scope, () -> service.applyDiscounts(orderId, 1, "discount-key", input));
    }

    private void expectDenied(Role role, String amount, String code) {
        assertThatThrownBy(() -> apply(role, amount))
                .isInstanceOfSatisfying(OrderFailure.class, failure -> assertThat(failure.code()).isEqualTo(code));
        assertThat(order.orderDiscount()).isNull();
        verify(transactions, never()).write(any());
    }
}
