package com.bf.order.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bf.common.dto.request.VietQrGenerationRequest;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrCode;
import com.bf.order.client.VietQrMerchantClient;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.dto.response.VietQrSessionResponse;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.api.OrderApi.PaymentInput;
import com.bf.order.repository.VietQrSessionRepository;
import com.bf.order.security.OrderScope;
import com.bf.order.security.TenantBranchScope;
import com.bf.order.service.OrderService;
import com.bf.order.service.impl.VietQrPaymentServiceImpl;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import tools.jackson.databind.json.JsonMapper;

@Tag("order-postgres")
class VietQrOrderPostgresTest {
    private static final OrderScope SCOPE = new OrderScope(UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), OrderScope.Role.CASHIER);

    private static final String SCHEMA = "vietqr_" + UUID.randomUUID().toString().replace("-", "");

    private static final String ROLE = SCHEMA + "_app";

    private static JdbcTemplate admin;

    private static OrderRepository orders;

    private static VietQrPaymentServiceImpl payments;

    private static VietQrMerchantClient merchant;

    private static UUID shiftId;
    private static OrderDependencies dependencies;
    private static OrderService service;

    @BeforeAll
    static void start() {
        String url = Objects.requireNonNull(System.getenv("ORDER_TEST_JDBC_URL"));
        if (!url.matches("jdbc:postgresql://(127[.]0[.]0[.]1|localhost):[0-9]+/order_us19_test")) {
            throw new IllegalStateException("VietQR test requires isolated order_us19_test");
        }
        var owner = new DriverManagerDataSource(url, System.getenv("ORDER_TEST_DB_USER"),
                System.getenv("ORDER_TEST_DB_PASSWORD"));
        admin = new JdbcTemplate(owner);
        String password = UUID.randomUUID().toString();
        admin.execute("CREATE ROLE " + ROLE + " LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD '" + password + "'");
        Flyway.configure().dataSource(owner).schemas(SCHEMA).defaultSchema(SCHEMA).load().migrate();
        admin.execute("GRANT USAGE ON SCHEMA " + SCHEMA + " TO " + ROLE);
        admin.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA " + SCHEMA + " TO " + ROLE);
        var source = new DriverManagerDataSource(url + "?currentSchema=" + SCHEMA, ROLE, password);
        var jdbc = new JdbcTemplate(source);
        var transactions = new OrderTransactionExecutor(jdbc, new JdbcTransactionManager(source),
                new OrderDatabaseRoleGuard(jdbc));
        orders = new OrderRepository(transactions, JsonMapper.builder().findAndAddModules().build());
        dependencies = mock(OrderDependencies.class);
        shiftId = UUID.randomUUID();
        when(dependencies.verifyShift(shiftId))
                .thenReturn(new Order.OpenShift(shiftId, SCOPE.tenantId(), SCOPE.branchId(), "OPEN"));
        merchant = mock(VietQrMerchantClient.class);
        when(merchant.generate(eq(SCOPE.tenantBranch()), any(VietQrGenerationRequest.class)))
                .thenReturn(new VietQrCode("simulated-qr", "001234", null));
        service = new OrderService(orders, transactions, dependencies);
        payments = new VietQrPaymentServiceImpl(transactions, orders, new VietQrSessionRepository(),
                merchant, dependencies, new OrderService(orders, transactions, dependencies));
    }

    @AfterAll
    static void stop() {
        if (admin != null) {
            admin.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
            admin.execute("DROP ROLE IF EXISTS " + ROLE);
        }
    }

    @Test
    void recordsSepayReferencesAndDeduplicatesBankCredits() {
        when(merchant.generate(eq(SCOPE.tenantBranch()), any(VietQrGenerationRequest.class)))
                .thenAnswer(invocation -> {
                    VietQrGenerationRequest request = invocation.getArgument(1);
                    return new VietQrCode("https://vietqr.app/img", "001234", null,
                            "S" + request.reference().substring(1));
                });
        try {
            var order = order(false);
            var session = as(() -> payments.create(order.order().orderId(), "sepay-request"));
            assertThat(session.reference()).startsWith("S");
            var credit = transfer(session, session.amount(), "sepay:bank-credit-1");
            assertThat(receive(SCOPE.tenantBranch(), credit)).isEqualTo("PAID");
            assertThat(receive(SCOPE.tenantBranch(), credit)).isEqualTo("PAID");
            assertThat(as(() -> orders.get(session.orderId()).order()).payments()).hasSize(1);
        } finally {
            when(merchant.generate(eq(SCOPE.tenantBranch()), any(VietQrGenerationRequest.class)))
                    .thenReturn(new VietQrCode("simulated-qr", "001234", null));
        }
    }

    @Test
    void chargesRemainingAmountAndConcurrentCallbacksCommitOnlyOneVietQrPayment() throws Exception {
        var order = order(true);
        var session = as(() -> payments.create(order.order().orderId(), "request-1"));
        assertThat(session.amount()).isEqualTo(400);
        assertThat(as(() -> payments.create(session.orderId(), "request-2")).reference()).isEqualTo(session.reference());
        var callback = transfer(session, 400, "bank-reference-1");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> receive(SCOPE.tenantBranch(), callback));
            var second = pool.submit(() -> receive(SCOPE.tenantBranch(), callback));
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo("PAID");
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo("PAID");
        }
        var paid = as(() -> orders.get(session.orderId()).order());
        assertThat(paid.status()).isEqualTo(Order.Status.PAID);
        assertThat(paid.payments()).hasSize(2);
        assertThat(as(() -> payments.get(session.orderId(), session.reference())).qrCode()).isNull();
        assertThat(as(() -> payments.receipts(session.orderId(), session.reference()))).hasSize(1);
        assertThat(admin.queryForObject("SELECT count(*) FROM " + SCHEMA
                + ".order_outbox WHERE order_id=? AND target='CASHFLOW'", Integer.class, session.orderId())).isEqualTo(1);
    }

    @Test
    void revokedCounterRequiresManagerReviewAtAnotherActivePos() {
        var original = UUID.randomUUID();
        var replacement = UUID.randomUUID();
        var manager = new OrderScope(SCOPE.tenantId(), SCOPE.branchId(), UUID.randomUUID(), OrderScope.Role.MANAGER);
        var stored = order(false);
        var id = stored.order().orderId();
        var input = new PaymentInput("CASH", BigDecimal.valueOf(500), null);
        try {
            when(dependencies.verifyShift(shiftId)).thenReturn(new Order.OpenShift(
                    shiftId, SCOPE.tenantId(), SCOPE.branchId(), "OPEN", original, "ACTIVE"));
            when(dependencies.currentPos()).thenReturn(replacement);
            assertThatThrownBy(() -> as(() -> service.pay(id, stored.version(), "wrong-pos", input)))
                    .hasMessage("ORIGINAL_COUNTER_REQUIRED");
            assertThatThrownBy(() -> as(() -> payments.create(id, "wrong-qr")))
                    .hasMessage("ORIGINAL_COUNTER_REQUIRED");
            when(dependencies.currentPos()).thenReturn(original);
            var qr = as(() -> payments.create(id, "before-revoke"));
            var incoming = transfer(qr, 500, "revoked-credit");
            when(dependencies.verifyShift(shiftId)).thenReturn(new Order.OpenShift(
                    shiftId, SCOPE.tenantId(), SCOPE.branchId(), "OPEN", original, "REVOKED"));
            assertThat(receive(SCOPE.tenantBranch(), incoming)).isEqualTo("REVIEW_COUNTER_REVOKED");
            assertThat(as(() -> orders.get(id).order().payments())).isEmpty();
            when(merchant.lookup(eq(SCOPE.tenantBranch()), any())).thenReturn(List.of(incoming));
            assertThatThrownBy(() -> OrderScopeContext.call(manager,
                    () -> payments.reconcile(id, qr.reference(), "Checked"))).hasMessage("ACTIVE_POS_REQUIRED");
            when(dependencies.currentPos()).thenReturn(replacement);
            assertThatThrownBy(() -> OrderScopeContext.call(manager,
                    () -> service.pay(id, stored.version(), "no-reason", input))).hasMessage("SUBSTITUTE_REASON_REQUIRED");
            var receipts = OrderScopeContext.call(manager,
                    () -> payments.reconcile(id, qr.reference(), "Checked"));
            assertThat(receipts.getFirst().status()).isEqualTo("PAID");
            assertThat(as(() -> orders.get(id).order().shiftId())).isEqualTo(shiftId);
            assertThat(admin.queryForObject("SELECT count(*) FROM " + SCHEMA
                    + ".order_payments WHERE order_id=? AND original_counter=? AND collecting_counter=?"
                    + " AND paid_by=? AND substitute_reason='Checked'", Integer.class, id, original,
                    replacement, manager.userId())).isEqualTo(1);
            assertThat(receive(SCOPE.tenantBranch(), incoming)).isEqualTo("PAID");
            assertThat(as(() -> orders.get(id).order().payments())).hasSize(1);
        } finally {
            when(dependencies.verifyShift(shiftId)).thenReturn(
                    new Order.OpenShift(shiftId, SCOPE.tenantId(), SCOPE.branchId(), "OPEN"));
        }
    }

    @Test
    void wrongBranchWrongAmountAndCanceledSessionCannotPayOrder() {
        var order = order(false);
        var session = as(() -> payments.create(order.order().orderId(), "request-3"));
        var foreign = new OrderScope(UUID.randomUUID(), SCOPE.branchId(), UUID.randomUUID(), OrderScope.Role.MANAGER);
        assertThatThrownBy(() -> receive(foreign.tenantBranch(), transfer(session, 500, "foreign-tenant")))
                .isInstanceOf(OrderFailure.class).hasMessage("VIETQR_SESSION_NOT_FOUND");
        for (Supplier<?> query : List.<Supplier<?>>of(
                () -> payments.get(session.orderId(), session.reference()),
                () -> payments.cancel(session.orderId(), session.reference()),
                () -> payments.receipts(session.orderId(), session.reference()),
                () -> payments.reconcile(session.orderId(), session.reference(), "Checked"))) {
            assertThatThrownBy(() -> OrderScopeContext.call(foreign, query))
                    .isInstanceOfSatisfying(OrderFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
        }
        assertThat(as(() -> payments.receipts(session.orderId(), session.reference()))).isEmpty();
        var wrongBranch = new TenantBranchScope(SCOPE.tenantId(), UUID.randomUUID());
        assertThatThrownBy(() -> receive(wrongBranch, transfer(session, 500, "wrong-branch")))
                .isInstanceOf(OrderFailure.class).hasMessage("VIETQR_SESSION_NOT_FOUND");
        assertThat(receive(SCOPE.tenantBranch(), transfer(session, 499, "underpaid"))).isEqualTo("REVIEW_UNDERPAID");
        assertThat(as(() -> orders.get(session.orderId()).order().payments())).isEmpty();

        var next = as(() -> payments.create(session.orderId(), "request-4"));
        as(() -> payments.cancel(next.orderId(), next.reference()));
        assertThat(receive(SCOPE.tenantBranch(), transfer(next, 500, "canceled"))).isEqualTo("REVIEW_SESSION_CLOSED");
        assertThat(as(() -> orders.get(next.orderId()).order().payments())).isEmpty();
    }

    @Test
    void lateDeliveryCanBeReconciledOnlyAfterProviderLookupAndApproverAudit() {
        var order = order(false);
        var session = as(() -> payments.create(order.order().orderId(), "request-expired"));
        var transfer = transfer(session, 500, "late-delivery");
        admin.update("UPDATE " + SCHEMA + ".order_vietqr_sessions SET expires_at=now()-interval '1 second', "
                + "created_at=now()-interval '10 minutes' WHERE reference=?", session.reference());
        var late = new VietQrTransfer(session.reference(), "001234", 500L, "C",
                "late-delivery", "late-delivery", Instant.now().minusSeconds(5).toEpochMilli());
        assertThat(receive(SCOPE.tenantBranch(), late)).isEqualTo("REVIEW_TRANSFER_TIME");
        assertThatThrownBy(() -> as(() -> payments.reconcile(session.orderId(), session.reference(), "verified")))
                .isInstanceOf(OrderFailure.class).hasMessage("VIETQR_REVIEW_FORBIDDEN");
        when(merchant.lookup(eq(SCOPE.tenantBranch()), any())).thenReturn(List.of(late));
        var owner = new OrderScope(SCOPE.tenantId(), SCOPE.branchId(), UUID.randomUUID(), OrderScope.Role.OWNER);
        var receipts = OrderScopeContext.call(owner,
                () -> payments.reconcile(session.orderId(), session.reference(), "Verified bank reference"));
        assertThat(receipts.getFirst().status()).isEqualTo("PAID");
        assertThat(as(() -> orders.get(session.orderId()).order().status())).isEqualTo(Order.Status.PAID);
        assertThat(admin.queryForObject("SELECT reviewed_by FROM " + SCHEMA
                + ".order_vietqr_transfers WHERE transaction_id=?", UUID.class, transfer.bankReference()))
                .isEqualTo(owner.userId());
    }

    private static OrderRepository.Stored order(boolean partial) {
        return as(() -> {
            Instant now = Instant.now();
            var shift = new Order.OpenShift(shiftId, SCOPE.tenantId(), SCOPE.branchId(), "OPEN");
            var order = new Order(UUID.randomUUID(), SCOPE.tenantId(), SCOPE.branchId(), shift,
                    UUID.randomUUID(), SCOPE.userId(), now, Order.Source.POS);
            var saved = orders.create(order);
            var quote = new Order.Quote(UUID.randomUUID(), BigDecimal.valueOf(500), BigDecimal.ZERO,
                    UUID.randomUUID(), "v1", now, List.of());
            order.add(new Order.Item(UUID.randomUUID(), quote, 1, null, Order.Progress.DRAFT, SCOPE.userId(), now));
            if (partial) {
                order.recordPayment(UUID.randomUUID(), "CASH", BigDecimal.valueOf(100), null, SCOPE.userId(), now);
            }
            return orders.save(saved, saved.version());
        });
    }

    private static VietQrTransfer transfer(VietQrSessionResponse session, long amount, String bankRef) {
        return new VietQrTransfer(session.reference(), "001234", amount, "C",
                bankRef, bankRef, Instant.now().toEpochMilli());
    }

    private static String receive(TenantBranchScope scope, VietQrTransfer transfer) {
        return OrderScopeContext.callInternal(scope, () -> payments.receive(transfer).status());
    }

    private static <T> T as(Supplier<T> task) {
        return OrderScopeContext.call(SCOPE, task);
    }
}
