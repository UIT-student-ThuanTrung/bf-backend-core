package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

/**
 * Real Cashflow HTTP/security/transaction chain and production migrations, never H2 or a service
 * mock.
 */
@Tag("cashflow-postgres")
class OrderPaymentPostgresTest {
    static HikariDataSource admin;
    static JdbcTemplate root, jdbc;
    static ConfigurableApplicationContext app;
    static TransactionTemplate tx;
    static CashShiftService service;
    static HttpClient client;
    static String schema, role, base;
    static final String secret = "cashflow-order-qa-only";
    static final UUID tenant = UUID.randomUUID(),
            branch = UUID.randomUUID(),
            shift = UUID.randomUUID(),
            order = UUID.randomUUID();
    static final JsonMapper json = JsonMapper.builder().findAndAddModules().build();

    record Payment(
            UUID eventId,
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            UUID orderId,
            UUID paymentId,
            String paymentMethod,
            BigDecimal amount,
            Instant occurredAt) {
        Payment alias() {
            return new Payment(
                    UUID.randomUUID(),
                    tenantId,
                    branchId,
                    shiftId,
                    orderId,
                    paymentId,
                    paymentMethod,
                    amount,
                    occurredAt);
        }
    }

    static Payment payment(String method, String amount) {
        return new Payment(
                UUID.randomUUID(),
                tenant,
                branch,
                shift,
                order,
                UUID.randomUUID(),
                method,
                new BigDecimal(amount),
                Instant.parse("2026-11-21T01:02:03Z"));
    }

    @BeforeAll
    static void start() {
        startWithCounterProviders("");
    }

    static void startWithCounterProviders(String urlBase, String... options) {
        String url = System.getenv("CASHFLOW_TEST_JDBC_URL"),
                user = System.getenv("CASHFLOW_TEST_DB_USER"),
                password = System.getenv("CASHFLOW_TEST_DB_PASSWORD");
        if (url == null
                || !url.matches(
                        "jdbc:postgresql://(127[.]0[.]0[.]1|localhost):[0-9]+/cashflow_order_test")
                || user == null
                || password == null) {
            throw new IllegalStateException("Isolated Cashflow QA configuration required");
        }
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(2);
        admin = new HikariDataSource(config);
        root = new JdbcTemplate(admin);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        schema = "cash_income_" + suffix;
        role = "cash_income_" + suffix;
        String runtimePassword = UUID.randomUUID().toString().replace("-", "");
        root.execute("CREATE SCHEMA " + schema);
        try (var connection = admin.getConnection();
                var statement = connection.createStatement()) {
            statement.execute(
                    "CREATE ROLE "
                            + role
                            + " LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOINHERIT"
                            + " PASSWORD '"
                            + runtimePassword
                            + "'");
        } catch (SQLException ex) {
            throw new IllegalStateException("Cannot create isolated Cashflow QA role");
        }
        Flyway.configure()
                .dataSource(admin)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .load()
                .migrate();
        root.execute("GRANT USAGE ON SCHEMA " + schema + " TO " + role);
        root.execute(
                "GRANT SELECT,INSERT ON "
                        + schema
                        + ".cashbook_entries,"
                        + schema
                        + ".cashflow_inbox TO "
                        + role);
        root.execute("GRANT SELECT,INSERT,UPDATE ON " + schema + ".cash_shifts TO " + role);
        root.execute("GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA " + schema + " TO " + role);
        app =
                new SpringApplicationBuilder(
                                CashflowServiceApplication.class, EvidenceConfiguration.class)
                        .properties(options)
                        .run(
                                "--server.port=0",
                                "--spring.datasource.url=" + url + "?currentSchema=" + schema,
                                "--spring.datasource.username=" + role,
                                "--spring.datasource.password=" + runtimePassword,
                                "--spring.flyway.enabled=false",
                                "--services.inventory.url=" + urlBase,
                                "--services.auth.url=" + urlBase,
                                "--services.order.url=" + urlBase,
                                "--cashflow.order-secret=" + secret,
                                "--security.internal.secret-key=" + secret,
                                "--server.address=127.0.0.1",
                                "--cashflow.inventory-secret=qa-expense-only",
                                "--logging.level.root=WARN");
        service = app.getBean(CashShiftService.class);
        jdbc = app.getBean(JdbcTemplate.class);
        tx = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));
        base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
        client = HttpClient.newHttpClient();
    }

    @BeforeEach
    void clear() {
        root.execute(
                "TRUNCATE "
                        + schema
                        + ".cashbook_attachments,"
                        + schema
                        + ".cashflow_inbox,"
                        + schema
                        + ".cashbook_entries,"
                        + schema
                        + ".cash_shifts");
    }

    @AfterAll
    static void stop() {
        if (client != null) {
            client.close();
        }
        if (app != null) {
            app.close();
        }
        if (root != null && schema != null) {
            root.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            root.execute("DROP ROLE IF EXISTS " + role);
        }
        if (admin != null) {
            admin.close();
        }
    }

    static HttpResponse<String> post(Payment p) throws Exception {
        return post(p, secret, p.tenantId(), p.branchId());
    }

    static HttpResponse<String> post(
            Payment p, String credential, UUID headerTenant, UUID headerBranch) throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create(base + "/internal/cashflow/receive"))
                        .header("Content-Type", "application/json")
                        .header("X-Internal-Secret", credential)
                        .header("X-Tenant-Id", headerTenant.toString())
                        .header("X-Branch-Id", headerBranch.toString())
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(p)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static void receive(Payment p) {
        service.recordOrderPayment(
                p.tenantId(),
                p.branchId(),
                p.shiftId(),
                p.orderId(),
                p.paymentId(),
                p.eventId(),
                p.paymentMethod(),
                p.amount(),
                json.writeValueAsString(p));
    }

    static int count(String table) {
        return root.queryForObject("SELECT count(*) FROM " + schema + "." + table, Integer.class);
    }

    @Test
    void refundReferenceIsPreservedForBankAndLegacyCashStillReplays() throws Exception {
        var bank = payment("VIETQR", "120000");
        var cash = payment("CASH", "50000");
        var bankRefund = refundBody(bank);
        bankRefund.put("manualQrRefundReference", "external-qr-refund-1");
        var cashRefund = refundBody(cash);
        assertThat(postRefund(bank, bankRefund).statusCode()).isEqualTo(200);
        assertThat(postRefund(bank, bankRefund).statusCode()).isEqualTo(200);
        assertThat(postRefund(cash, cashRefund).statusCode()).isEqualTo(200);
        cashRefund.putNull("manualQrRefundReference");
        assertThat(postRefund(cash, cashRefund).statusCode()).isEqualTo(200);
        bankRefund.put("manualQrRefundReference", "changed-qr-refund");
        assertThat(postRefund(bank, bankRefund).statusCode()).isEqualTo(409);

        assertThat(root.queryForList("SELECT fund FROM " + schema
                + ".cashbook_entries WHERE source_type='ORDER_REFUND' AND direction='OUT'",
                String.class)).containsExactlyInAnyOrder("BANK", "CASH");
        assertThat(root.queryForObject("SELECT amount FROM " + schema
                + ".cashbook_entries WHERE source_id=? AND fund='BANK'",
                BigDecimal.class, bank.paymentId())).isEqualByComparingTo("120000");
        assertThat(root.queryForObject("SELECT payload->>'manualQrRefundReference' FROM " + schema
                + ".cashflow_inbox WHERE event_id=?", String.class, bank.eventId()))
                .isEqualTo("external-qr-refund-1");
        assertThat(root.queryForObject("SELECT jsonb_exists(payload::jsonb,'manualQrRefundReference') FROM " + schema
                + ".cashflow_inbox WHERE event_id=?", Boolean.class, cash.eventId())).isFalse();
        assertThat(count("cashflow_inbox")).isEqualTo(2);
    }

    private static ObjectNode refundBody(Payment payment) {
        return json.createObjectNode()
                .put("eventId", payment.eventId().toString())
                .put("tenantId", payment.tenantId().toString())
                .put("branchId", payment.branchId().toString())
                .put("shiftId", payment.shiftId().toString())
                .put("orderId", payment.orderId().toString())
                .put("refundId", payment.paymentId().toString())
                .put("paymentMethod", payment.paymentMethod())
                .put("amount", payment.amount())
                .put("reason", "Refund");
    }

    private static HttpResponse<String> postRefund(Payment payment, JsonNode body)
            throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create(base + "/internal/cashflow/refund"))
                        .header("Content-Type", "application/json")
                        .header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", payment.tenantId().toString())
                        .header("X-Branch-Id", payment.branchId().toString())
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void twoPaymentsPostTwoEntriesBeforeAndAfterSettlementAndBothReplay() throws Exception {
        var a = payment("CASH", "40000");
        var b = payment("CARD", "60000");
        assertThat(post(a).statusCode()).isEqualTo(200);
        assertThat(count("cashbook_entries")).isEqualTo(1);
        assertThat(post(b).statusCode()).isEqualTo(200);
        assertThat(post(a).statusCode()).isEqualTo(200);
        assertThat(post(b).statusCode()).isEqualTo(200);
        assertThat(count("cashbook_entries")).isEqualTo(2);
        assertThat(count("cashflow_inbox")).isEqualTo(2);
        assertThat(
                        root.queryForObject(
                                "SELECT sum(amount) FROM " + schema + ".cashbook_entries",
                                BigDecimal.class))
                .isEqualByComparingTo("100000");
        assertThat(
                        root.queryForList(
                                "SELECT source_id FROM " + schema + ".cashbook_entries",
                                UUID.class))
                .containsExactlyInAnyOrder(a.paymentId(), b.paymentId());
    }

    @Test
    void aNewEventForTheSamePaymentAcknowledgesTheAliasWithoutAnotherCashbookEntry()
            throws Exception {
        var a = payment("CASH", "40000");
        var alias = a.alias();
        assertThat(post(a).statusCode()).isEqualTo(200);
        var response = post(alias);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json.readTree(response.body()).at("/data/eventId").asText())
                .isEqualTo(alias.eventId().toString());
        assertThat(post(alias).statusCode()).isEqualTo(200);
        assertThat(count("cashbook_entries")).isEqualTo(1);
        assertThat(count("cashflow_inbox")).isEqualTo(2);
    }

    @Test
    void changedBusinessContentConflictsForBothSameEventAndAlias() throws Exception {
        var a = payment("CARD", "40000");
        assertThat(post(a).statusCode()).isEqualTo(200);
        for (UUID eventId : List.of(a.eventId(), UUID.randomUUID())) {
            var changed =
                    List.of(
                            new Payment(
                                    eventId,
                                    tenant,
                                    branch,
                                    shift,
                                    order,
                                    a.paymentId(),
                                    "CARD",
                                    new BigDecimal("40001"),
                                    a.occurredAt()),
                            new Payment(
                                    eventId,
                                    tenant,
                                    branch,
                                    shift,
                                    order,
                                    a.paymentId(),
                                    "OTHER",
                                    a.amount(),
                                    a.occurredAt()),
                            new Payment(
                                    eventId,
                                    tenant,
                                    branch,
                                    UUID.randomUUID(),
                                    order,
                                    a.paymentId(),
                                    "CARD",
                                    a.amount(),
                                    a.occurredAt()),
                            new Payment(
                                    eventId,
                                    tenant,
                                    branch,
                                    shift,
                                    UUID.randomUUID(),
                                    a.paymentId(),
                                    "CARD",
                                    a.amount(),
                                    a.occurredAt()),
                            new Payment(
                                    eventId,
                                    tenant,
                                    branch,
                                    shift,
                                    order,
                                    a.paymentId(),
                                    "CARD",
                                    a.amount(),
                                    a.occurredAt().plusSeconds(1)));
            for (var p : changed) {
                assertThat(post(p).statusCode())
                        .as("event/payment content conflict")
                        .isEqualTo(409);
            }
        }
        assertThat(count("cashbook_entries")).isEqualTo(1);
        assertThat(count("cashflow_inbox")).isEqualTo(1);
    }

    @Test
    void eventIdentityCannotBeReusedForAnotherPaymentOrTenant() throws Exception {
        var a = payment("CASH", "40000");
        assertThat(post(a).statusCode()).isEqualTo(200);
        var changedPayment =
                new Payment(
                        a.eventId(),
                        tenant,
                        branch,
                        shift,
                        order,
                        UUID.randomUUID(),
                        "CASH",
                        a.amount(),
                        a.occurredAt());
        var changedTenant =
                new Payment(
                        a.eventId(),
                        UUID.randomUUID(),
                        branch,
                        shift,
                        order,
                        UUID.randomUUID(),
                        "CASH",
                        a.amount(),
                        a.occurredAt());
        assertThat(post(changedPayment).statusCode()).isEqualTo(409);
        assertThat(post(changedTenant).statusCode()).isEqualTo(409);
        assertThat(count("cashbook_entries")).isEqualTo(1);
        assertThat(count("cashflow_inbox")).isEqualTo(1);
    }

    @Test
    void samePaymentCannotBeMovedToAnotherBranch() throws Exception {
        var a = payment("CASH", "40000");
        assertThat(post(a).statusCode()).isEqualTo(200);
        var changed =
                new Payment(
                        UUID.randomUUID(),
                        tenant,
                        UUID.randomUUID(),
                        shift,
                        order,
                        a.paymentId(),
                        "CASH",
                        a.amount(),
                        a.occurredAt());
        assertThat(post(changed).statusCode()).isEqualTo(409);
        assertThat(count("cashbook_entries")).isEqualTo(1);
        assertThat(count("cashflow_inbox")).isEqualTo(1);
    }

    @Test
    void concurrentEventAliasesPostOneBusinessEffect() throws Exception {
        var a = payment("CASH", "40000");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(6)) {
            var futures = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 12; i++) {
                var p = i % 2 == 0 ? a : a.alias();
                futures.add(
                        pool.submit(
                                () -> {
                                    start.await();
                                    return post(p).statusCode();
                                }));
            }
            start.countDown();
            for (var future : futures) {
                assertThat(future.get(30, TimeUnit.SECONDS)).isEqualTo(200);
            }
        }
        assertThat(count("cashbook_entries")).isEqualTo(1);
    }

    @Test
    void rollbackNeverCommitsAnInboxOrCashbookReceipt() throws Exception {
        var a = payment("CASH", "40000");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            receive(a);
                                            throw new IllegalStateException(
                                                    "failure before commit");
                                        }))
                .hasMessage("failure before commit");
        assertThat(count("cashbook_entries")).isZero();
        assertThat(count("cashflow_inbox")).isZero();
        assertThat(post(a).statusCode()).isEqualTo(200);
    }

    @Test
    void runtimeLoginIsNonOwnerAndNativeRlsHidesBothTables() throws Exception {
        var a = payment("CASH", "40000");
        assertThat(post(a).statusCode()).isEqualTo(200);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT current_user=session_user AND current_user<>?",
                                Boolean.class,
                                System.getenv("CASHFLOW_TEST_DB_USER")))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cashbook_entries", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cashflow_inbox", Integer.class))
                .isZero();
        tx.execute(
                s -> {
                    jdbc.queryForObject(
                            "select set_config('app.tenant_id',?,true)",
                            String.class,
                            tenant.toString());
                    jdbc.queryForObject(
                            "select set_config('app.branch_id',?,true)",
                            String.class,
                            UUID.randomUUID().toString());
                    assertThat(
                                    jdbc.queryForObject(
                                            "SELECT count(*) FROM cashbook_entries", Integer.class))
                            .isZero();
                    return null;
                });
    }

    @Test
    void authenticationAndScopeMismatchFailBeforePosting() throws Exception {
        var a = payment("CASH", "40000");
        assertThat(post(a, "wrong", tenant, branch).statusCode()).isEqualTo(401);
        assertThat(post(a, secret, tenant, UUID.randomUUID()).statusCode()).isEqualTo(400);
        assertThat(count("cashbook_entries")).isZero();
        assertThat(count("cashflow_inbox")).isZero();
    }

    @Test
    void invalidMoneyAndMethodNeverReachTheCashbook() throws Exception {
        for (String amount : List.of("0", "-1", "1.5", "100000000000000")) {
            assertThat(post(payment("CASH", amount)).statusCode()).isEqualTo(400);
        }
        assertThat(post(payment("UNKNOWN", "1")).statusCode()).isEqualTo(400);
        assertThat(count("cashbook_entries")).isZero();
        assertThat(count("cashflow_inbox")).isZero();
    }

    @Test
    void legacySinglePaymentWithoutPaymentIdRemainsReplayable() throws Exception {
        var a = payment("CASH", "40000");
        var legacy =
                new Payment(
                        a.eventId(),
                        tenant,
                        branch,
                        shift,
                        order,
                        null,
                        a.paymentMethod(),
                        a.amount(),
                        a.occurredAt());
        assertThat(post(legacy).statusCode()).isEqualTo(200);
        assertThat(post(legacy.alias()).statusCode()).isEqualTo(200);
        assertThat(count("cashbook_entries")).isEqualTo(1);
        assertThat(
                        root.queryForObject(
                                "SELECT source_id FROM " + schema + ".cashbook_entries",
                                UUID.class))
                .isEqualTo(order);
    }

    @Test
    void historicalInboxUsingOrderSourceIdStillValidatesTheOriginalPayment() throws Exception {
        var a = payment("CASH", "40000");
        assertThat(post(a).statusCode()).isEqualTo(200);
        root.update(
                "UPDATE " + schema + ".cashflow_inbox SET source_id=? WHERE event_id=?",
                order,
                a.eventId());
        assertThat(post(a.alias()).statusCode()).isEqualTo(200);
        assertThat(count("cashbook_entries")).isEqualTo(1);
    }

    private static void seedShift(UUID rowTenant, UUID rowBranch, UUID id) {
        root.update(
                "INSERT INTO "
                        + schema
                        + ".cash_shifts(shift_id,tenant_id,branch_id,opened_by) VALUES (?,?,?,?)",
                id,
                rowTenant,
                rowBranch,
                UUID.randomUUID());
    }

    private static HttpRequest.Builder shiftRequest(
            String path, String userRole, UUID scopedTenant, UUID scopedBranch) {
        var request =
                HttpRequest.newBuilder(URI.create(base + path))
                        .timeout(Duration.ofSeconds(15))
                        .header("X-Tenant-Id", scopedTenant.toString())
                        .header("X-Branch-Id", scopedBranch.toString());
        if (userRole != null) {
            request.header("X-Internal-Secret", secret)
                    .header("X-User-Id", UUID.randomUUID().toString())
                    .header("X-User-Role", userRole);
        }
        return request;
    }

    @Test
    void anonymousShiftReadCannotSelectTenantAndBranch() throws Exception {
        seedShift(tenant, branch, shift);
        var response =
                client.send(
                        shiftRequest("/api/v1/shifts/current", null, tenant, branch).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void verifiedShiftReadUsesDelegatedScopeAndRealNonOwnerRls() throws Exception {
        seedShift(tenant, branch, shift);
        UUID otherBranch = UUID.randomUUID(), otherTenant = UUID.randomUUID();
        seedShift(tenant, otherBranch, UUID.randomUUID());
        seedShift(otherTenant, branch, UUID.randomUUID());
        for (String userRole : List.of("OWNER", "MANAGER", "CASHIER", "WAITER")) {
            var response =
                    client.send(
                            shiftRequest(
                                            "/api/v1/shifts/current?tenantId="
                                                    + otherTenant
                                                    + "&branchId="
                                                    + otherBranch,
                                            userRole,
                                            tenant,
                                            branch)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(json.readTree(response.body()).at("/data/shiftId").asText())
                    .isEqualTo(shift.toString());
        }
        var denied =
                shiftRequest("/api/v1/shifts/current", "CASHIER", otherTenant, otherBranch)
                        .setHeader("X-Internal-Secret", "wrong-qa-secret");
        assertThat(
                        client.send(denied.GET().build(), HttpResponse.BodyHandlers.ofString())
                                .statusCode())
                .isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cash_shifts", Integer.class)).isZero();
        tx.execute(
                status -> {
                    jdbc.queryForObject(
                            "select set_config('app.tenant_id',?,true)",
                            String.class,
                            tenant.toString());
                    jdbc.queryForObject(
                            "select set_config('app.branch_id',?,true)",
                            String.class,
                            branch.toString());
                    assertThat(
                                    jdbc.queryForObject(
                                            "SELECT count(*) FROM cash_shifts", Integer.class))
                            .isEqualTo(1);
                    assertThat(
                                    jdbc.queryForObject(
                                            "SELECT count(*) FROM cash_shifts WHERE tenant_id=? OR"
                                                    + " branch_id=?",
                                            Integer.class,
                                            otherTenant,
                                            otherBranch))
                            .isZero();
                    return null;
                });
        assertThat(
                        root.queryForObject(
                                "SELECT count(*) FROM " + schema + ".cash_shifts", Integer.class))
                .isEqualTo(3);
    }

    @Test
    void waiterReadCannotOpenOrCloseShifts() throws Exception {
        seedShift(tenant, branch, shift);
        assertThat(
                        client.send(
                                        shiftRequest(
                                                        "/api/v1/shifts/current",
                                                        "WAITER",
                                                        tenant,
                                                        branch)
                                                .GET()
                                                .build(),
                                        HttpResponse.BodyHandlers.ofString())
                                .statusCode())
                .isEqualTo(200);
        var open =
                shiftRequest("/api/v1/shifts/open", "WAITER", tenant, UUID.randomUUID())
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}"));
        var close =
                shiftRequest("/api/v1/shifts/" + shift + "/close", "WAITER", tenant, branch)
                        .header("Content-Type", "application/json")
                        .POST(
                                HttpRequest.BodyPublishers.ofString(
                                        json.writeValueAsString(Map.of("actualCashBalance", 0))));
        assertThat(client.send(open.build(), HttpResponse.BodyHandlers.ofString()).statusCode())
                .isEqualTo(403);
        assertThat(client.send(close.build(), HttpResponse.BodyHandlers.ofString()).statusCode())
                .isEqualTo(403);
        assertThat(
                        root.queryForObject(
                                "SELECT count(*) FROM " + schema + ".cash_shifts", Integer.class))
                .isEqualTo(1);
        assertThat(
                        root.queryForObject(
                                "SELECT status FROM " + schema + ".cash_shifts WHERE shift_id=?",
                                String.class,
                                shift))
                .isEqualTo("OPEN");
        assertThat(count("cashbook_entries")).isZero();
        assertThat(count("cashflow_inbox")).isZero();
    }

    @Test
    void existingOperatorOpenCloseAndInternalVerifyRemainCompatible() throws Exception {
        for (String userRole : List.of("OWNER", "MANAGER", "CASHIER")) {
            UUID activeBranch = UUID.randomUUID();
            var open =
                    shiftRequest("/api/v1/shifts/open", userRole, tenant, activeBranch)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}"));
            var opened = client.send(open.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(opened.statusCode()).isEqualTo(200);
            UUID id = UUID.fromString(json.readTree(opened.body()).at("/data/shiftId").asText());
            var verify =
                    HttpRequest.newBuilder(URI.create(base + "/internal/cashflow/verify-shift"))
                            .timeout(Duration.ofSeconds(15))
                            .header("Content-Type", "application/json")
                            .header("X-Internal-Secret", secret)
                            .header("X-Tenant-Id", tenant.toString())
                            .header("X-Branch-Id", activeBranch.toString())
                            .POST(
                                    HttpRequest.BodyPublishers.ofString(
                                            json.writeValueAsString(Map.of("shiftId", id))));
            assertThat(
                            client.send(verify.build(), HttpResponse.BodyHandlers.ofString())
                                    .statusCode())
                    .isEqualTo(200);
            var close =
                    shiftRequest("/api/v1/shifts/" + id + "/close", userRole, tenant, activeBranch)
                            .header("Content-Type", "application/json")
                            .POST(
                                    HttpRequest.BodyPublishers.ofString(
                                            json.writeValueAsString(
                                                    Map.of("actualCashBalance", 0))));
            assertThat(
                            client.send(close.build(), HttpResponse.BodyHandlers.ofString())
                                    .statusCode())
                    .isEqualTo(200);
            assertThat(
                            root.queryForObject(
                                    "SELECT status FROM "
                                            + schema
                                            + ".cash_shifts WHERE shift_id=?",
                                    String.class,
                                    id))
                    .isEqualTo("CLOSED");
        }
    }

    /** Observes the existing template; neither datasource nor transaction manager is replaced. */
    @TestConfiguration(proxyBeanMethods = false)
    static class EvidenceConfiguration {
        @Bean
        static BeanPostProcessor observeJdbc() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (!(bean instanceof JdbcTemplate template)) {
                        return bean;
                    }
                    return Mockito.mock(
                            JdbcTemplate.class,
                            Mockito.withSettings()
                                    .spiedInstance(template)
                                    .defaultAnswer(
                                            invocation -> {
                                                Object result = invocation.callRealMethod();
                                                Trace trace = armed;
                                                if (trace != null
                                                        && invocation.getArguments().length > 0
                                                        && invocation.getArgument(0)
                                                                instanceof String sql) {
                                                    trace.observe(
                                                            sql,
                                                            invocation.getRawArguments(),
                                                            template.getDataSource());
                                                }
                                                ShiftProbe probe = shiftArmed;
                                                if (probe != null
                                                        && invocation.getArguments().length > 0
                                                        && invocation.getArgument(0)
                                                                instanceof String sql) {
                                                    probe.observe(
                                                            sql, template.getDataSource(), result);
                                                }
                                                return result;
                                            }));
                }
            };
        }
    }

    enum Fault {
        NONE,
        COMMIT_BARRIER,
        AFTER_INBOX,
        BEFORE_COMMIT
    }

    static volatile Trace armed;

    static class Trace {
        final Fault fault;
        final CountDownLatch atCommit = new CountDownLatch(1);
        final CountDownLatch releaseCommit = new CountDownLatch(1);
        final CountDownLatch completed = new CountDownLatch(1);
        final List<Map<String, Object>> steps = new ArrayList<>();
        Connection bound;
        long thread;
        int completion;
        boolean failed;
        boolean scopeCleared;

        Trace(Fault fault) {
            this.fault = fault;
        }

        synchronized void observe(String sql, Object[] arguments, DataSource dataSource)
                throws SQLException {
            String normalized = sql.toLowerCase(Locale.ROOT).strip();
            String step;
            String key = "";
            if (normalized.startsWith("select rolsuper")) {
                step = "role";
            } else if (normalized.contains("set_config('app.tenant_id'")) {
                step = "tenant";
            } else if (normalized.contains("set_config('app.branch_id'")) {
                step = "branch";
            } else if (normalized.contains("pg_advisory_xact_lock")) {
                var values = new ArrayList<Object>();
                for (Object argument : arguments) {
                    if (argument instanceof Object[] array) {
                        values.addAll(Arrays.asList(array));
                    } else {
                        values.add(argument);
                    }
                }
                key =
                        values.stream()
                                .filter(String.class::isInstance)
                                .map(String.class::cast)
                                .filter(
                                        value ->
                                                value.startsWith("cashflow-event:")
                                                        || value.startsWith("order-payment:"))
                                .findFirst()
                                .orElse("");
                if (key.isEmpty()) {
                    return;
                }
                step = key.startsWith("cashflow-event:") ? "event_lock" : "payment_lock";
            } else if (normalized.startsWith("select payload =")) {
                step = "event_read";
            } else if (normalized.startsWith("select e.branch_id=")) {
                step = "payment_read";
            } else if (normalized.startsWith("insert into cashflow_inbox")) {
                step = "inbox_write";
            } else if (normalized.startsWith("insert into cashbook_entries")) {
                step = "cashbook_write";
            } else {
                return;
            }
            if (thread != 0 && thread != Thread.currentThread().threadId()) {
                return;
            }
            if (!steps.isEmpty() && steps.getLast().get("step").equals(step)) {
                return; // JdbcTemplate overload delegation is the same observed SQL operation.
            }
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(TransactionSynchronizationManager.hasResource(dataSource)).isTrue();
            Connection connection = DataSourceUtils.getConnection(dataSource);
            if (bound == null) {
                bound = connection;
                thread = Thread.currentThread().threadId();
                TransactionSynchronizationManager.registerSynchronization(
                        new TransactionSynchronization() {
                            @Override
                            public void beforeCommit(boolean readOnly) {
                                if (fault == Fault.COMMIT_BARRIER) {
                                    atCommit.countDown();
                                    await(releaseCommit);
                                }
                                if (fault == Fault.BEFORE_COMMIT) {
                                    throw new IllegalStateException("AR22 owned precommit fault");
                                }
                            }

                            @Override
                            public void afterCompletion(int status) {
                                completion = status;
                                try (var statement = bound.createStatement();
                                        var result =
                                                statement.executeQuery(
                                                        "select"
                                                            + " nullif(current_setting('app.tenant_id',true),'')"
                                                            + " is null and"
                                                            + " nullif(current_setting('app.branch_id',true),'')"
                                                            + " is null")) {
                                    result.next();
                                    scopeCleared = result.getBoolean(1);
                                } catch (SQLException failure) {
                                    throw new IllegalStateException(
                                            "Cannot observe transaction-local cleanup", failure);
                                } finally {
                                    completed.countDown();
                                }
                            }
                        });
            }
            assertThat(connection).isSameAs(bound);
            assertThat(connection.getAutoCommit()).isFalse();
            assertThat(connection.getTransactionIsolation())
                    .isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            try (var statement = connection.createStatement();
                    var result =
                            statement.executeQuery(
                                    """
                                    select pg_backend_pid(),txid_current(),
                                        current_setting('app.tenant_id',true),current_setting('app.branch_id',true),
                                        (select count(*) from cashflow_inbox),(select count(*) from cashbook_entries)
                                    """)) {
                result.next();
                var row = new LinkedHashMap<String, Object>();
                row.put("step", step);
                row.put("pid", result.getInt(1));
                row.put("xid", result.getLong(2));
                row.put("tenant", result.getString(3));
                row.put("branch", result.getString(4));
                row.put("inbox", result.getInt(5));
                row.put("cashbook", result.getInt(6));
                row.put("connectionIdentity", System.identityHashCode(connection));
                row.put("isolation", connection.getTransactionIsolation());
                row.put("active", true);
                if (!key.isEmpty()) {
                    row.put("lockKey", key);
                }
                steps.add(row);
            } finally {
                DataSourceUtils.releaseConnection(connection, dataSource);
            }
            if (fault == Fault.AFTER_INBOX && step.equals("inbox_write") && !failed) {
                failed = true;
                throw new IllegalStateException("AR22 owned fault between inbox and cashbook");
            }
        }
    }

    static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(20, TimeUnit.SECONDS))
                    .as("bounded evidence synchronization")
                    .isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Evidence synchronization interrupted", failure);
        }
    }

    @AfterEach
    void disarm() {
        ShiftProbe probe = shiftArmed;
        shiftArmed = null;
        if (probe != null) {
            probe.release();
        }
        Trace trace = armed;
        armed = null;
        if (trace != null) {
            trace.releaseCommit.countDown();
        }
    }

    static void writeEvidence(String name, Trace trace, Map<String, Object> observations)
            throws Exception {
        var directory = Path.of("build", "ar22-transaction-evidence");
        Files.createDirectories(directory);
        var report = new LinkedHashMap<String, Object>();
        report.put("manager", app.getBean(PlatformTransactionManager.class).getClass().getName());
        report.put("datasource", app.getBean(DataSource.class).getClass().getName());
        report.put("runtime", root.queryForObject("select version()", String.class));
        report.put("fault", trace.fault.name());
        report.put("steps", trace.steps);
        report.put("completion", trace.completion);
        report.put("sameConnectionScopeCleared", trace.scopeCleared);
        report.put("observations", observations);
        Files.writeString(directory.resolve(name + ".json"), json.writeValueAsString(report));
    }

    @Test
    void storeUsesOneRealTransactionAndHttpAckWaitsForPhysicalCommit() throws Exception {
        assertThat(app.getBean(PlatformTransactionManager.class))
                .isInstanceOf(JdbcTransactionManager.class);
        assertThat(AopUtils.isAopProxy(service)).isTrue();
        var a = payment("CASH", "100");
        var trace = new Trace(Fault.COMMIT_BARRIER);
        armed = trace;
        try (var worker = Executors.newSingleThreadExecutor()) {
            var response = worker.submit(() -> post(a));
            try {
                await(trace.atCommit);
                assertThat(response.isDone())
                        .as("no HTTP ACK while beforeCommit is blocked")
                        .isFalse();
                assertThat(count("cashflow_inbox")).isZero();
                assertThat(count("cashbook_entries")).isZero();
                assertThat(trace.steps)
                        .extracting(row -> row.get("step"))
                        .containsExactly(
                                "role",
                                "tenant",
                                "branch",
                                "event_lock",
                                "payment_lock",
                                "event_read",
                                "payment_read",
                                "inbox_write",
                                "cashbook_write");
                for (String property : List.of("pid", "xid", "connectionIdentity", "isolation")) {
                    assertThat(
                                    trace.steps.stream()
                                            .map(row -> row.get(property))
                                            .distinct()
                                            .count())
                            .isEqualTo(1);
                }
                assertThat(trace.steps.get(3).get("lockKey"))
                        .isEqualTo("cashflow-event:" + a.eventId());
                assertThat(trace.steps.get(4).get("lockKey"))
                        .isEqualTo("order-payment:" + tenant + ":" + a.paymentId());
                assertThat(trace.steps.getLast().get("inbox")).isEqualTo(1);
                assertThat(trace.steps.getLast().get("cashbook")).isEqualTo(1);
                assertThat(trace.steps.getLast().get("tenant")).isEqualTo(tenant.toString());
                assertThat(trace.steps.getLast().get("branch")).isEqualTo(branch.toString());
            } finally {
                trace.releaseCommit.countDown();
            }
            var ack = response.get(25, TimeUnit.SECONDS);
            assertThat(ack.statusCode()).isEqualTo(200);
            assertThat(json.readTree(ack.body()).at("/data/durable").asBoolean()).isTrue();
            assertThat(json.readTree(ack.body()).at("/data/eventId").asText())
                    .isEqualTo(a.eventId().toString());
        }
        await(trace.completed);
        assertThat(trace.completion).isEqualTo(TransactionSynchronization.STATUS_COMMITTED);
        assertThat(trace.scopeCleared).isTrue();
        assertThat(count("cashflow_inbox")).isEqualTo(1);
        assertThat(count("cashbook_entries")).isEqualTo(1);
        writeEvidence(
                "commit-barrier",
                trace,
                Map.of(
                        "observerBeforeInbox",
                        0,
                        "observerBeforeCashbook",
                        0,
                        "observerAfterInbox",
                        1,
                        "observerAfterCashbook",
                        1,
                        "ackAfterCommit",
                        true));
    }

    private static void assertFaultRollback(Fault fault) throws Exception {
        var a = payment("CARD", "100");
        var trace = new Trace(fault);
        armed = trace;
        var rejected = post(a);
        assertThat(rejected.statusCode()).isNotEqualTo(200);
        assertThat(json.readTree(rejected.body()).path("success").asBoolean()).isFalse();
        await(trace.completed);
        armed = null;
        assertThat(trace.completion).isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(trace.scopeCleared).isTrue();
        assertThat(count("cashflow_inbox")).isZero();
        assertThat(count("cashbook_entries")).isZero();
        var last = trace.steps.getLast();
        assertThat(last.get("inbox")).isEqualTo(1);
        assertThat(last.get("cashbook")).isEqualTo(fault == Fault.AFTER_INBOX ? 0 : 1);
        assertThat(post(a).statusCode()).isEqualTo(200);
        assertThat(post(a).statusCode()).isEqualTo(200);
        assertThat(count("cashflow_inbox")).isEqualTo(1);
        assertThat(count("cashbook_entries")).isEqualTo(1);
        writeEvidence(
                fault.name().toLowerCase(Locale.ROOT),
                trace,
                Map.of(
                        "failureHttpStatus",
                        rejected.statusCode(),
                        "observerAfterFailureInbox",
                        0,
                        "observerAfterFailureCashbook",
                        0,
                        "retryEffectCount",
                        1));
    }

    @Test
    void failureBetweenWritesRollsBackInboxAndAllowsSafeRetry() throws Exception {
        assertFaultRollback(Fault.AFTER_INBOX);
    }

    @Test
    void precommitFailureNeverEmitsDurableAckAndClearsScope() throws Exception {
        assertFaultRollback(Fault.BEFORE_COMMIT);
    }

    @Test
    void concurrentExactEventReplayCommitsOnlyOneIncome() throws Exception {
        var a = payment("CASH", "101");
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(6)) {
            var responses = new ArrayList<Future<Integer>>();
            for (int n = 0; n < 8; n++) {
                responses.add(
                        pool.submit(
                                () -> {
                                    await(gate);
                                    return post(a).statusCode();
                                }));
            }
            gate.countDown();
            for (var response : responses) {
                assertThat(response.get(30, TimeUnit.SECONDS)).isEqualTo(200);
            }
        }
        assertThat(count("cashflow_inbox")).isEqualTo(1);
        assertThat(count("cashbook_entries")).isEqualTo(1);
        assertThat(
                        root.queryForObject(
                                "select sum(amount) from " + schema + ".cashbook_entries",
                                BigDecimal.class))
                .isEqualByComparingTo("101");
    }

    @Test
    void orphanInboxNeverAcknowledgesOrCreatesMoney() throws Exception {
        var a = payment("CASH", "100");
        root.update(
                "insert into "
                        + schema
                        + ".cashflow_inbox(event_id,tenant_id,branch_id,source_type,source_id,payload)"
                        + " values (?,?,?,'ORDER_PAYMENT',?,?::jsonb)",
                a.eventId(),
                tenant,
                branch,
                a.paymentId(),
                json.writeValueAsString(a));
        assertThat(post(a).statusCode()).isEqualTo(409);
        assertThat(count("cashflow_inbox")).isEqualTo(1);
        assertThat(count("cashbook_entries")).isZero();
    }

    @Test
    void missingOriginalInboxProducesNullComparisonAndIsNotRepaired() throws Exception {
        var a = payment("CASH", "100");
        root.update(
                "insert into "
                        + schema
                        + ".cashbook_entries(tenant_id,branch_id,source_type,source_id,event_id,fund,direction,amount,shift_id)"
                        + " values (?,?,'ORDER_PAYMENT',?,?,'CASH','IN',?,?)",
                tenant,
                branch,
                a.paymentId(),
                a.eventId(),
                a.amount(),
                shift);
        assertThat(
                        root.queryForObject(
                                "select i.source_type='ORDER_PAYMENT' from "
                                        + schema
                                        + ".cashbook_entries e left join "
                                        + schema
                                        + ".cashflow_inbox i on i.event_id=e.event_id",
                                Boolean.class))
                .isNull();
        assertThat(post(a.alias()).statusCode()).isEqualTo(409);
        assertThat(count("cashflow_inbox")).isZero();
        assertThat(count("cashbook_entries")).isEqualTo(1);
    }

    @Test
    void invisibleEventOrLedgerCollisionLeavesNoAliasInbox() throws Exception {
        var a = payment("CASH", "100");
        assertThat(post(a).statusCode()).isEqualTo(200);
        var changed =
                new Payment(
                        UUID.randomUUID(),
                        tenant,
                        UUID.randomUUID(),
                        shift,
                        order,
                        a.paymentId(),
                        a.paymentMethod(),
                        a.amount(),
                        a.occurredAt());
        assertThat(post(changed).statusCode()).isEqualTo(409);
        var reused =
                new Payment(
                        a.eventId(),
                        UUID.randomUUID(),
                        branch,
                        shift,
                        order,
                        UUID.randomUUID(),
                        a.paymentMethod(),
                        a.amount(),
                        a.occurredAt());
        assertThat(post(reused).statusCode()).isEqualTo(409);
        assertThat(count("cashflow_inbox")).isEqualTo(1);
        assertThat(count("cashbook_entries")).isEqualTo(1);
    }

    @Test
    void committedDeliveryAfterShiftCloseKeepsFundAmountAndImmutableLedger() throws Exception {
        seedShift(tenant, branch, shift);
        service.closeShift(tenant, branch, shift, UUID.randomUUID(), BigDecimal.ZERO);
        var a = payment("OTHER", "100");
        assertThat(post(a).statusCode()).isEqualTo(200);
        var row =
                root.queryForMap(
                        "select fund,direction,amount,source_id,shift_id from "
                                + schema
                                + ".cashbook_entries");
        assertThat(row.get("fund")).isEqualTo("BANK");
        assertThat(row.get("direction")).isEqualTo("IN");
        assertThat((BigDecimal) row.get("amount")).isEqualByComparingTo("100");
        assertThat(row.get("source_id")).isEqualTo(a.paymentId());
        assertThat(row.get("shift_id")).isEqualTo(shift);
        assertThatThrownBy(() -> root.update("update " + schema + ".cashbook_entries set amount=1"))
                .hasMessageContaining("Cashbook is immutable");
        assertThat(post(a.alias()).statusCode()).isEqualTo(200);
        assertThat(count("cashbook_entries")).isEqualTo(1);
        assertThat(
                        root.queryForObject(
                                "select amount from " + schema + ".cashbook_entries",
                                BigDecimal.class))
                .isEqualByComparingTo("100");
    }

    // Baseline characterization, not approval of undesirable concurrent-close behavior.
    static volatile ShiftProbe shiftArmed;

    enum ShiftMode {
        NORMAL,
        OPEN_RACE,
        CLOSE_RACE,
        CLOSE_ROLLBACK,
        COMMIT_BARRIER,
        AFTER_WRITE,
        BEFORE_COMMIT
    }

    static class ShiftProbe {
        final ShiftMode mode;
        final UUID scopeTenant, scopeBranch;
        final CountDownLatch firstRead = new CountDownLatch(1);
        final CountDownLatch bothRead = new CountDownLatch(2);
        final CountDownLatch firstRelease = new CountDownLatch(1);
        final CountDownLatch secondRelease = new CountDownLatch(1);
        final CountDownLatch atCommit = new CountDownLatch(1);
        final CountDownLatch commitRelease = new CountDownLatch(1);
        final Map<Long, ShiftTransaction> transactions = new ConcurrentHashMap<>();
        volatile long firstThread;

        ShiftProbe(ShiftMode mode) {
            this(mode, tenant, branch);
        }

        ShiftProbe(ShiftMode mode, UUID scopeTenant, UUID scopeBranch) {
            this.mode = mode;
            this.scopeTenant = scopeTenant;
            this.scopeBranch = scopeBranch;
        }

        void release() {
            firstRelease.countDown();
            secondRelease.countDown();
            commitRelease.countDown();
        }

        void observe(String sql, DataSource ds, Object result) throws SQLException {
            String n = sql.toLowerCase(Locale.ROOT).strip();
            String step;
            if (n.startsWith("select rolsuper")) {
                step = "role";
            } else if (n.contains("set_config('app.tenant_id'")) {
                step = "tenant";
            } else if (n.contains("set_config('app.branch_id'")) {
                step = "branch";
            } else if (n.startsWith("select shift_id")) {
                step = n.contains("where shift_id") ? "by_id" : "current";
            } else if (n.startsWith("insert into cash_shifts")) {
                step = "insert";
            } else if (n.startsWith("update cash_shifts")) {
                step = "close";
            } else {
                return;
            }
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(TransactionSynchronizationManager.hasResource(ds)).isTrue();
            Connection c = DataSourceUtils.getConnection(ds);
            long threadId = Thread.currentThread().threadId();
            ShiftTransaction facts = transactions.get(threadId);
            if (facts == null) {
                facts = new ShiftTransaction(c);
                transactions.put(threadId, facts);
                ShiftTransaction captured = facts;
                TransactionSynchronizationManager.registerSynchronization(
                        new TransactionSynchronization() {
                            @Override
                            public void beforeCommit(boolean readOnly) {
                                if (mode == ShiftMode.COMMIT_BARRIER) {
                                    atCommit.countDown();
                                    await(commitRelease);
                                }
                                if (mode == ShiftMode.CLOSE_ROLLBACK
                                        && Thread.currentThread().threadId() == firstThread) {
                                    atCommit.countDown();
                                    await(commitRelease);
                                    throw new IllegalStateException(
                                            "AR22 close precommit rollback");
                                }
                                if (mode == ShiftMode.BEFORE_COMMIT) {
                                    throw new IllegalStateException("AR22 shift precommit fault");
                                }
                            }

                            @Override
                            public void afterCompletion(int status) {
                                captured.completion = status;
                                try (var st = c.createStatement();
                                        var rs =
                                                st.executeQuery(
                                                        "select"
                                                            + " nullif(current_setting('app.tenant_id',true),'')"
                                                            + " is null and"
                                                            + " nullif(current_setting('app.branch_id',true),'')"
                                                            + " is null")) {
                                    rs.next();
                                    captured.scopeCleared = rs.getBoolean(1);
                                } catch (SQLException ex) {
                                    throw new IllegalStateException(ex);
                                }
                            }
                        });
            }
            assertThat(c).isSameAs(facts.connection);
            assertThat(c.getAutoCommit()).isFalse();
            assertThat(c.getTransactionIsolation())
                    .isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            // JdbcTemplate overload delegation reports the same SQL operation more than once.
            if (!facts.steps.isEmpty() && step.equals(facts.steps.getLast().get("step"))) {
                return;
            }
            try (var st = c.createStatement();
                    var rs =
                            st.executeQuery(
                                    "select pg_backend_pid(),txid_current_if_assigned(),"
                                        + "current_setting('app.tenant_id',true),current_setting('app.branch_id',true),(select"
                                        + " rolsuper or rolbypassrls from pg_roles where"
                                        + " rolname=current_user)")) {
                rs.next();
                var row = new LinkedHashMap<String, Object>();
                row.put("step", step);
                row.put("sql", sql);
                if (step.equals("close") && result instanceof Integer count) {
                    row.put("affectedRows", count);
                }
                if (step.equals("by_id")
                        && result instanceof List<?> rows
                        && !rows.isEmpty()
                        && rows.getFirst() instanceof CashShiftStore.ShiftRow read) {
                    row.put("observedStatus", read.status());
                    row.put("observedShiftId", read.shiftId());
                    row.put("observedTenantId", read.tenantId());
                    row.put("observedBranchId", read.branchId());
                }
                row.put("pid", rs.getInt(1));
                row.put("xid", rs.getObject(2));
                row.put("tenant", rs.getString(3));
                row.put("branch", rs.getString(4));
                row.put("bypass", rs.getBoolean(5));
                row.put("active", true);
                row.put("readOnly", c.isReadOnly());
                row.put("isolation", c.getTransactionIsolation());
                row.put("connectionIdentity", System.identityHashCode(c));
                facts.steps.add(row);
                assertThat(rs.getBoolean(5)).isFalse();
                if (step.equals("branch")
                        || step.equals("current")
                        || step.equals("by_id")
                        || step.equals("insert")
                        || step.equals("close")) {
                    assertThat(rs.getString(3)).isEqualTo(scopeTenant.toString());
                    assertThat(rs.getString(4)).isEqualTo(scopeBranch.toString());
                }
            } finally {
                DataSourceUtils.releaseConnection(c, ds);
            }
            boolean raceRead =
                    mode == ShiftMode.OPEN_RACE && step.equals("current")
                            || (mode == ShiftMode.CLOSE_RACE || mode == ShiftMode.CLOSE_ROLLBACK)
                                    && step.equals("by_id");
            if (raceRead && !facts.rendezvoused) {
                facts.rendezvoused = true;
                synchronized (this) {
                    if (firstThread == 0) {
                        firstThread = threadId;
                    }
                }
                firstRead.countDown();
                bothRead.countDown();
                await(threadId == firstThread ? firstRelease : secondRelease);
            }
            if (mode == ShiftMode.AFTER_WRITE && (step.equals("insert") || step.equals("close"))) {
                throw new IllegalStateException("AR22 shift after-write fault");
            }
        }

        void verify(int expectedSteps, boolean readOnly, int completion) {
            assertThat(app.getBean(PlatformTransactionManager.class))
                    .isInstanceOf(JdbcTransactionManager.class);
            assertThat(app.getBean(DataSource.class)).isInstanceOf(HikariDataSource.class);
            assertThat(AopUtils.isAopProxy(service)).isTrue();
            assertThat(transactions).hasSize(1);
            for (var facts : transactions.values()) {
                assertThat(facts.steps).hasSize(expectedSteps);
                assertThat(facts.completion).isEqualTo(completion);
                assertThat(facts.scopeCleared).isTrue();
                for (String property :
                        List.of("pid", "connectionIdentity", "isolation", "readOnly")) {
                    assertThat(
                                    facts.steps.stream()
                                            .map(row -> row.get(property))
                                            .distinct()
                                            .count())
                            .isEqualTo(1);
                }
                assertThat(facts.steps.getFirst().get("readOnly")).isEqualTo(readOnly);
                assertThat(
                                facts.steps.stream()
                                        .map(row -> row.get("xid"))
                                        .filter(Objects::nonNull)
                                        .distinct()
                                        .count())
                        .isLessThanOrEqualTo(1);
            }
        }

        void write(String name, Map<String, Object> observations) throws Exception {
            var report = new LinkedHashMap<String, Object>();
            report.put(
                    "manager", app.getBean(PlatformTransactionManager.class).getClass().getName());
            report.put("datasource", app.getBean(DataSource.class).getClass().getName());
            report.put("provider", root.queryForObject("select version()", String.class));
            report.put("mode", mode.name());
            report.put("observations", observations);
            report.put(
                    "transactions",
                    transactions.values().stream()
                            .map(
                                    f -> {
                                        var m = new LinkedHashMap<String, Object>();
                                        m.put("steps", f.steps);
                                        m.put("completion", f.completion);
                                        m.put("scopeCleared", f.scopeCleared);
                                        return m;
                                    })
                            .toList());
            Path dir = Path.of("build", "ar22-shift-evidence");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(name + ".json"), json.writeValueAsString(report));
        }
    }

    static class ShiftTransaction {
        final Connection connection;
        final List<Map<String, Object>> steps = new ArrayList<>();
        boolean rendezvoused, scopeCleared;
        int completion = -1;

        ShiftTransaction(Connection connection) {
            this.connection = connection;
        }
    }

    static HttpResponse<String> shiftPost(String path, UUID actor, String body) throws Exception {
        return client.send(
                shiftRequest(path, "CASHIER", tenant, branch)
                        .setHeader("X-User-Id", actor.toString())
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static int shiftCount() {
        return root.queryForObject(
                "SELECT count(*) FROM " + schema + ".cash_shifts", Integer.class);
    }

    @Test
    void shiftBaselineMapsAllFieldsDefaultsAndClosedVisibility() {
        UUID actor = UUID.randomUUID();
        assertThat(service.findCurrentOpenShift(tenant, branch)).isEmpty();
        var opened = service.openShift(tenant, branch, actor, null);
        assertThat(opened.shiftId()).isNotNull();
        assertThat(opened.tenantId()).isEqualTo(tenant);
        assertThat(opened.branchId()).isEqualTo(branch);
        assertThat(opened.status()).isEqualTo("OPEN");
        assertThat(opened.openedBy()).isEqualTo(actor);
        assertThat(opened.openedAt()).isNotNull();
        assertThat(opened.closedBy()).isNull();
        assertThat(opened.closedAt()).isNull();
        assertThat(opened.initialBalance()).isEqualByComparingTo("0");
        assertThat(opened.actualCashBalance()).isNull();
        assertThat(service.findCurrentOpenShift(tenant, branch)).contains(opened);
        assertThat(service.verifyShift(tenant, branch, opened.shiftId())).isEqualTo(opened);
        UUID closer = UUID.randomUUID();
        var closed =
                service.closeShift(
                        tenant, branch, opened.shiftId(), closer, new BigDecimal("1234"));
        assertThat(closed.shiftId()).isEqualTo(opened.shiftId());
        assertThat(closed.tenantId()).isEqualTo(tenant);
        assertThat(closed.branchId()).isEqualTo(branch);
        assertThat(closed.status()).isEqualTo("CLOSED");
        assertThat(closed.openedBy()).isEqualTo(actor);
        assertThat(closed.openedAt()).isEqualTo(opened.openedAt());
        assertThat(closed.closedBy()).isEqualTo(closer);
        assertThat(closed.closedAt()).isNotNull();
        assertThat(closed.initialBalance()).isEqualByComparingTo("0");
        assertThat(closed.actualCashBalance()).isEqualByComparingTo("1234");
        assertThat(service.getShift(tenant, branch, opened.shiftId())).isEqualTo(closed);
        assertThat(service.verifyShift(tenant, branch, opened.shiftId())).isEqualTo(closed);
        assertThat(service.findCurrentOpenShift(tenant, branch)).isEmpty();
        var explicit = service.openShift(tenant, branch, actor, new BigDecimal("500"));
        assertThat(explicit.initialBalance()).isEqualByComparingTo("500");
        // Direct service permits null close amount; HTTP still requires the field.
        assertThat(
                        service.closeShift(tenant, branch, explicit.shiftId(), actor, null)
                                .actualCashBalance())
                .isNull();
    }

    @Test
    void shiftBaselineHttpStatusErrorsAndNoCurrentEnvelope() throws Exception {
        UUID actor = UUID.randomUUID();
        var empty =
                client.send(
                        shiftRequest("/api/v1/shifts/current", "CASHIER", tenant, branch)
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(empty.statusCode()).isEqualTo(200);
        assertThat(
                        json.readTree(empty.body()).path("data").isMissingNode()
                                || json.readTree(empty.body()).path("data").isNull())
                .isTrue();
        assertThat(shiftPost("/api/v1/shifts/open", actor, "{\"initialBalance\":-1}").statusCode())
                .isEqualTo(400);
        var open = shiftPost("/api/v1/shifts/open", actor, "{}");
        assertThat(open.statusCode()).isEqualTo(200);
        assertThat(open.body()).contains("Shift opened successfully");
        UUID id = UUID.fromString(json.readTree(open.body()).at("/data/shiftId").asText());
        var duplicate = shiftPost("/api/v1/shifts/open", actor, "{}");
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(duplicate.body()).contains("An open shift already exists for this branch");
        assertThat(shiftPost("/api/v1/shifts/" + id + "/close", actor, "{}").statusCode())
                .isEqualTo(400);
        assertThat(
                        shiftPost(
                                        "/api/v1/shifts/" + id + "/close",
                                        actor,
                                        "{\"actualCashBalance\":-1}")
                                .statusCode())
                .isEqualTo(400);
        var missing =
                shiftPost(
                        "/api/v1/shifts/" + UUID.randomUUID() + "/close",
                        actor,
                        "{\"actualCashBalance\":0}");
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(missing.body()).contains("Shift not found");
        var closed =
                shiftPost("/api/v1/shifts/" + id + "/close", actor, "{\"actualCashBalance\":7}");
        assertThat(closed.statusCode()).isEqualTo(200);
        assertThat(closed.body()).contains("Shift closed successfully");
        var again =
                shiftPost("/api/v1/shifts/" + id + "/close", actor, "{\"actualCashBalance\":8}");
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(again.body()).contains("Shift is not OPEN");
        assertThat(service.getShift(tenant, branch, id).actualCashBalance())
                .isEqualByComparingTo("7");
    }

    @Test
    void shiftBaselineForeignScopesRlsAndUnsafeRoleRefusal() {
        seedShift(tenant, branch, shift);
        for (UUID[] scope :
                List.of(
                        new UUID[] {UUID.randomUUID(), branch},
                        new UUID[] {tenant, UUID.randomUUID()})) {
            assertThat(service.findCurrentOpenShift(scope[0], scope[1])).isEmpty();
            assertThatThrownBy(() -> service.getShift(scope[0], scope[1], shift))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("404 NOT_FOUND")
                    .hasMessageContaining("Shift not found");
            assertThatThrownBy(
                            () ->
                                    service.closeShift(
                                            scope[0],
                                            scope[1],
                                            shift,
                                            UUID.randomUUID(),
                                            BigDecimal.TEN))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("404 NOT_FOUND");
            tx.executeWithoutResult(
                    status -> {
                        jdbc.queryForObject(
                                "select set_config('app.tenant_id',?,true)",
                                String.class,
                                scope[0].toString());
                        jdbc.queryForObject(
                                "select set_config('app.branch_id',?,true)",
                                String.class,
                                scope[1].toString());
                        assertThat(
                                        jdbc.queryForObject(
                                                "SELECT count(*) FROM cash_shifts", Integer.class))
                                .isZero();
                        assertThat(
                                        jdbc.update(
                                                "UPDATE cash_shifts SET status='CLOSED' WHERE"
                                                        + " shift_id=?",
                                                shift))
                                .isZero();
                    });
        }
        assertThat(service.getShift(tenant, branch, shift).status()).isEqualTo("OPEN");
        var unsafe =
                new CashShiftService(
                        new CashShiftStore(root), Mockito.mock(OrderPaymentStore.class));
        var adminTx = new TransactionTemplate(new JdbcTransactionManager(admin));
        assertThatThrownBy(
                        () ->
                                adminTx.execute(
                                        status -> unsafe.findCurrentOpenShift(tenant, branch)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Cashflow runtime cannot bypass RLS");
        assertThat(shiftCount()).isEqualTo(1);
    }

    @Test
    void shiftBaselineReadOnlyTransactionAndPooledScopeCleanup() throws Exception {
        seedShift(tenant, branch, shift);
        for (String operation : List.of("current", "get", "verify")) {
            var probe = new ShiftProbe(ShiftMode.NORMAL);
            shiftArmed = probe;
            if (operation.equals("current")) {
                service.findCurrentOpenShift(tenant, branch);
            } else if (operation.equals("get")) {
                service.getShift(tenant, branch, shift);
            } else {
                service.verifyShift(tenant, branch, shift);
            }
            probe.verify(4, true, TransactionSynchronization.STATUS_COMMITTED);
            probe.write("read-" + operation, Map.of("operation", operation));
            shiftArmed = null;
        }
        try (var connection = app.getBean(DataSource.class).getConnection();
                var st = connection.createStatement();
                var rs =
                        st.executeQuery(
                                "select nullif(current_setting('app.tenant_id',true),'') is null"
                                        + " and nullif(current_setting('app.branch_id',true),'') is"
                                        + " null")) {
            rs.next();
            assertThat(rs.getBoolean(1)).isTrue();
        }
    }

    @Test
    void shiftBaselineConcurrentOpenUsesUniqueIndexAndActualHttpConflict() throws Exception {
        assertThat(
                        root.queryForObject(
                                "select indexdef from pg_indexes where schemaname=? and"
                                        + " indexname='uk_open_shift_per_branch'",
                                String.class,
                                schema))
                .contains("UNIQUE INDEX", "tenant_id, branch_id", "status");
        var probe = new ShiftProbe(ShiftMode.OPEN_RACE);
        shiftArmed = probe;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first =
                    workers.submit(() -> shiftPost("/api/v1/shifts/open", UUID.randomUUID(), "{}"));
            try {
                await(probe.firstRead);
                var second =
                        workers.submit(
                                () -> shiftPost("/api/v1/shifts/open", UUID.randomUUID(), "{}"));
                await(probe.bothRead);
                probe.firstRelease.countDown();
                probe.secondRelease.countDown();
                var a = first.get(20, TimeUnit.SECONDS);
                var b = second.get(20, TimeUnit.SECONDS);
                assertThat(List.of(a.statusCode(), b.statusCode()))
                        .containsExactlyInAnyOrder(200, 409);
                var loser = a.statusCode() == 409 ? a : b;
                assertThat(loser.body())
                        .contains(
                                "Database constraint violation: duplicate record or invalid"
                                        + " reference");
                assertThat(shiftCount()).isEqualTo(1);
                shiftArmed = null;
                assertThat(service.findCurrentOpenShift(tenant, branch)).isPresent();
                assertThat(probe.transactions).hasSize(2);
                assertThat(
                                probe.transactions.values().stream()
                                        .map(f -> f.steps.getFirst().get("pid"))
                                        .distinct()
                                        .count())
                        .isEqualTo(2);
                assertThat(probe.transactions.values().stream().map(f -> f.completion))
                        .containsExactlyInAnyOrder(
                                TransactionSynchronization.STATUS_COMMITTED,
                                TransactionSynchronization.STATUS_ROLLED_BACK);
                probe.write(
                        "concurrent-open",
                        Map.of(
                                "statuses",
                                List.of(a.statusCode(), b.statusCode()),
                                "loserBody",
                                loser.body(),
                                "openRows",
                                1));
            } finally {
                probe.release();
                shiftArmed = null;
            }
        }
    }

    @Test
    void shiftConcurrentCloseFirstArrivalWinsAndProtectsCommittedFields() throws Exception {
        verifyCloseRace(true);
    }

    @Test
    void shiftConcurrentCloseSecondArrivalWinsAndProtectsCommittedFields() throws Exception {
        verifyCloseRace(false);
    }

    @Test
    void shiftBaselineOpenAndCloseAckWaitForCommitAndScopeClears() throws Exception {
        UUID actor = UUID.randomUUID();
        for (boolean close : List.of(false, true)) {
            var probe = new ShiftProbe(ShiftMode.COMMIT_BARRIER);
            shiftArmed = probe;
            UUID id =
                    close
                            ? root.queryForObject(
                                    "SELECT shift_id FROM " + schema + ".cash_shifts", UUID.class)
                            : null;
            try (var worker = Executors.newSingleThreadExecutor()) {
                var result =
                        worker.submit(
                                () ->
                                        shiftPost(
                                                close
                                                        ? "/api/v1/shifts/" + id + "/close"
                                                        : "/api/v1/shifts/open",
                                                actor,
                                                close ? "{\"actualCashBalance\":9}" : "{}"));
                try {
                    await(probe.atCommit);
                    assertThat(result.isDone()).isFalse();
                    if (close) {
                        assertThat(
                                        root.queryForObject(
                                                "SELECT status FROM " + schema + ".cash_shifts",
                                                String.class))
                                .isEqualTo("OPEN");
                    } else {
                        assertThat(shiftCount()).isZero();
                    }
                    probe.commitRelease.countDown();
                    assertThat(result.get(20, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
                    probe.verify(12, false, TransactionSynchronization.STATUS_COMMITTED);
                    probe.write(
                            close ? "close-commit" : "open-commit",
                            Map.of("httpAckBeforeCommit", false, "rowsAfterCommit", shiftCount()));
                } finally {
                    probe.release();
                    shiftArmed = null;
                }
            }
        }
    }

    @Test
    void shiftBaselineAfterWriteAndPrecommitFaultsRollBackOpenAndClose() throws Exception {
        for (ShiftMode mode : List.of(ShiftMode.AFTER_WRITE, ShiftMode.BEFORE_COMMIT)) {
            var openProbe = new ShiftProbe(mode);
            shiftArmed = openProbe;
            assertThatThrownBy(
                            () ->
                                    service.openShift(
                                            tenant, branch, UUID.randomUUID(), BigDecimal.TEN))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("AR22 shift");
            shiftArmed = null;
            assertThat(shiftCount()).isZero();
            openProbe.verify(
                    mode == ShiftMode.AFTER_WRITE ? 8 : 12,
                    false,
                    TransactionSynchronization.STATUS_ROLLED_BACK);
            openProbe.write(
                    "open-rollback-" + mode,
                    Map.of(
                            "rows",
                            0,
                            "limitation",
                            "beforeCommit fault does not model every physical commit failure"));
            seedShift(tenant, branch, shift);
            var closeProbe = new ShiftProbe(mode);
            shiftArmed = closeProbe;
            assertThatThrownBy(
                            () ->
                                    service.closeShift(
                                            tenant,
                                            branch,
                                            shift,
                                            UUID.randomUUID(),
                                            BigDecimal.TEN))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("AR22 shift");
            shiftArmed = null;
            var row = service.getShift(tenant, branch, shift);
            assertThat(row.status()).isEqualTo("OPEN");
            assertThat(row.closedAt()).isNull();
            assertThat(row.closedBy()).isNull();
            assertThat(row.actualCashBalance()).isNull();
            closeProbe.verify(
                    mode == ShiftMode.AFTER_WRITE ? 8 : 12,
                    false,
                    TransactionSynchronization.STATUS_ROLLED_BACK);
            closeProbe.write("close-rollback-" + mode, Map.of("row", row));
            root.update("DELETE FROM " + schema + ".cash_shifts WHERE shift_id=?", shift);
        }
    }

    static HttpResponse<String> closeHttp(
            UUID scopedTenant, UUID scopedBranch, UUID id, UUID actor, int balance)
            throws Exception {
        return client.send(
                shiftRequest(
                                "/api/v1/shifts/" + id + "/close",
                                "CASHIER",
                                scopedTenant,
                                scopedBranch)
                        .setHeader("X-User-Id", actor.toString())
                        .header("Content-Type", "application/json")
                        .POST(
                                HttpRequest.BodyPublishers.ofString(
                                        json.writeValueAsString(
                                                Map.of("actualCashBalance", balance))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static Map<String, Object> closingData(UUID id) {
        return root.queryForMap(
                "SELECT shift_id,tenant_id,branch_id,status,closed_by,closed_at,actual_cash_balance"
                        + " FROM "
                        + schema
                        + ".cash_shifts WHERE shift_id=?",
                id);
    }

    static void lifecycleConflict(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(409);
        var body = json.readTree(response.body());
        assertThat(body.path("success").asBoolean()).isFalse();
        assertThat(body.path("code").asInt()).isEqualTo(409);
        assertThat(body.path("message").asText()).isEqualTo("Shift is not OPEN");
        assertThat(body.path("data").isMissingNode() || body.path("data").isNull()).isTrue();
    }

    static void assertBothReadOpen(ShiftProbe probe) {
        assertThat(probe.transactions).hasSize(2);
        assertThat(
                        probe.transactions.values().stream()
                                .map(t -> t.steps.getFirst().get("pid"))
                                .distinct()
                                .count())
                .isEqualTo(2);
        for (var t : probe.transactions.values()) {
            assertThat(
                            t.steps.stream()
                                    .filter(r -> r.get("step").equals("by_id"))
                                    .findFirst()
                                    .orElseThrow()
                                    .get("observedStatus"))
                    .isEqualTo("OPEN");
        }
    }

    static void assertCompletedCompetition(ShiftProbe probe) {
        for (var t : probe.transactions.values()) {
            assertThat(t.scopeCleared).isTrue();
            assertThat(t.steps.stream().map(r -> r.get("pid")).distinct().count()).isEqualTo(1);
            assertThat(t.steps.stream().map(r -> r.get("connectionIdentity")).distinct().count())
                    .isEqualTo(1);
            assertThat(t.steps.stream().map(r -> r.get("isolation")))
                    .containsOnly(Connection.TRANSACTION_READ_COMMITTED);
            assertThat(t.steps.stream().map(r -> r.get("readOnly"))).containsOnly(false);
            assertThat(
                            t.steps.stream()
                                    .map(r -> r.get("xid"))
                                    .filter(Objects::nonNull)
                                    .distinct()
                                    .count())
                    .isLessThanOrEqualTo(1);
        }
        assertThat(probe.transactions.values().stream().map(t -> t.completion))
                .containsExactlyInAnyOrder(
                        TransactionSynchronization.STATUS_COMMITTED,
                        TransactionSynchronization.STATUS_ROLLED_BACK);
    }

    static void verifyCloseRace(boolean firstWins) throws Exception {
        seedShift(tenant, branch, shift);
        UUID firstActor = UUID.randomUUID(), secondActor = UUID.randomUUID();
        var probe = new ShiftProbe(ShiftMode.CLOSE_RACE);
        shiftArmed = probe;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(() -> closeHttp(tenant, branch, shift, firstActor, 111));
            try {
                await(probe.firstRead);
                var b = workers.submit(() -> closeHttp(tenant, branch, shift, secondActor, 222));
                await(probe.bothRead);
                assertBothReadOpen(probe);
                assertThat(closingData(shift).get("status")).isEqualTo("OPEN");
                if (firstWins) {
                    probe.firstRelease.countDown();
                } else {
                    probe.secondRelease.countDown();
                }
                var winner = (firstWins ? a : b).get(20, TimeUnit.SECONDS);
                assertThat(winner.statusCode()).isEqualTo(200);
                assertThat(json.readTree(winner.body()).path("success").asBoolean()).isTrue();
                var committed = closingData(shift);
                assertThat(committed.get("status")).isEqualTo("CLOSED");
                assertThat(committed.get("closed_by"))
                        .isEqualTo(firstWins ? firstActor : secondActor);
                assertThat(committed.get("closed_at")).isNotNull();
                assertThat((BigDecimal) committed.get("actual_cash_balance"))
                        .isEqualByComparingTo(firstWins ? "111" : "222");
                if (firstWins) {
                    probe.secondRelease.countDown();
                } else {
                    probe.firstRelease.countDown();
                }
                var loser = (firstWins ? b : a).get(20, TimeUnit.SECONDS);
                lifecycleConflict(loser);
                var persisted = closingData(shift);
                assertThat(persisted).isEqualTo(committed);
                assertCompletedCompetition(probe);
                assertThat(
                                probe.transactions.values().stream()
                                        .flatMap(t -> t.steps.stream())
                                        .filter(r -> r.get("step").equals("close"))
                                        .map(r -> r.get("affectedRows")))
                        .containsExactlyInAnyOrder(1, 0);
                probe.write(
                        firstWins ? "C1-first-arrival-wins" : "C2-second-arrival-wins",
                        Map.of(
                                "case",
                                firstWins ? "C1" : "C2",
                                "winner",
                                firstWins ? "A" : "B",
                                "statuses",
                                List.of(a.get().statusCode(), b.get().statusCode()),
                                "winnerBody",
                                winner.body(),
                                "loserBody",
                                loser.body(),
                                "committedBeforeLoser",
                                committed,
                                "persistedAfterLoser",
                                persisted,
                                "winningFieldsPreserved",
                                true,
                                "ordering",
                                "both observeOPEN; winner commits/HTTP200; loser attempts"
                                        + " conditionalUPDATE/HTTP409"));
            } finally {
                probe.release();
                shiftArmed = null;
            }
        }
    }

    static Map<String, Object> awaitRowLockWait(int waitingPid, int blockingPid) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        var pause = new CountDownLatch(1);
        do {
            var state =
                    root.queryForMap(
                            "SELECT pid,wait_event_type,wait_event,pg_blocking_pids(pid) AS"
                                + " blockers, ?::int=ANY(pg_blocking_pids(pid)) AS blocked_by_first"
                                + " FROM pg_stat_activity WHERE pid=?",
                            blockingPid,
                            waitingPid);
            var blockers = (Array) state.get("blockers");
            state.put("blockers", Arrays.asList((Object[]) blockers.getArray()));
            blockers.free();
            if (Boolean.TRUE.equals(state.get("blocked_by_first"))) {
                assertThat(state.get("wait_event_type")).isEqualTo("Lock");
                return state;
            }
            pause.await(
                    10, TimeUnit.MILLISECONDS); // Bounded polling of observed database lock state.
        } while (System.nanoTime() < deadline);
        throw new AssertionError(
                "Competing UPDATE did not reach the observed PostgreSQL row-lock wait");
    }

    @Test
    void shiftConcurrentCloseRollbackLetsBlockedCompetitorCommit() throws Exception {
        seedShift(tenant, branch, shift);
        UUID actorA = UUID.randomUUID(), actorB = UUID.randomUUID();
        var probe = new ShiftProbe(ShiftMode.CLOSE_ROLLBACK);
        shiftArmed = probe;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(() -> closeHttp(tenant, branch, shift, actorA, 111));
            try {
                await(probe.firstRead);
                var b = workers.submit(() -> closeHttp(tenant, branch, shift, actorB, 222));
                await(probe.bothRead);
                assertBothReadOpen(probe);
                probe.firstRelease.countDown();
                await(probe.atCommit);
                assertThat(a.isDone()).isFalse();
                assertThat(closingData(shift).get("status")).isEqualTo("OPEN");
                int pidA =
                        (Integer)
                                probe.transactions
                                        .get(probe.firstThread)
                                        .steps
                                        .getFirst()
                                        .get("pid");
                int pidB =
                        (Integer)
                                probe.transactions.entrySet().stream()
                                        .filter(e -> e.getKey() != probe.firstThread)
                                        .findFirst()
                                        .orElseThrow()
                                        .getValue()
                                        .steps
                                        .getFirst()
                                        .get("pid");
                probe.secondRelease.countDown();
                var lockWait = awaitRowLockWait(pidB, pidA);
                assertThat(b.isDone()).isFalse();
                probe.commitRelease.countDown();
                var failed = a.get(20, TimeUnit.SECONDS);
                var successful = b.get(20, TimeUnit.SECONDS);
                assertThat(failed.statusCode()).isEqualTo(400);
                assertThat(failed.body()).contains("AR22 close precommit rollback");
                assertThat(successful.statusCode()).isEqualTo(200);
                var persisted = closingData(shift);
                assertThat(persisted.get("status")).isEqualTo("CLOSED");
                assertThat(persisted.get("closed_by")).isEqualTo(actorB);
                assertThat(persisted.get("closed_at")).isNotNull();
                assertThat((BigDecimal) persisted.get("actual_cash_balance"))
                        .isEqualByComparingTo("222");
                assertCompletedCompetition(probe);
                assertThat(
                                probe.transactions.values().stream()
                                        .flatMap(t -> t.steps.stream())
                                        .filter(r -> r.get("step").equals("close"))
                                        .map(r -> r.get("affectedRows")))
                        .containsOnly(1);
                probe.write(
                        "C3-first-update-rolls-back",
                        Map.of(
                                "case",
                                "C3",
                                "statuses",
                                List.of(failed.statusCode(), successful.statusCode()),
                                "actualNativeLockWait",
                                lockWait,
                                "final",
                                persisted,
                                "failedActor",
                                actorA,
                                "committedActor",
                                actorB,
                                "faultLimitation",
                                "controlled beforeCommit fault; not every physical commit failure",
                                "ordering",
                                "both readOPEN; A updates1; B waits on A in PostgreSQL; A precommit"
                                        + " fault/rollback; B updates1 and commits200"));
            } finally {
                probe.release();
                shiftArmed = null;
            }
        }
    }

    static void writeCloseCase(String name, Map<String, Object> observations) throws Exception {
        var dir = Path.of("build", "ar22-shift-evidence");
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve(name + ".json"),
                json.writeValueAsString(
                        Map.of(
                                "provider",
                                root.queryForObject("select version()", String.class),
                                "observations",
                                observations)));
    }

    @Test
    void shiftSequentialCloseConflictProtectsAllCommittedClosingFields() throws Exception {
        seedShift(tenant, branch, shift);
        UUID actor = UUID.randomUUID();
        var first = closeHttp(tenant, branch, shift, actor, 111);
        assertThat(first.statusCode()).isEqualTo(200);
        var committed = closingData(shift);
        var repeated = closeHttp(tenant, branch, shift, UUID.randomUUID(), 222);
        lifecycleConflict(repeated);
        var persisted = closingData(shift);
        assertThat(persisted).isEqualTo(committed);
        assertThat(service.findCurrentOpenShift(tenant, branch)).isEmpty();
        writeCloseCase(
                "C4-sequential-repeat",
                Map.of(
                        "case",
                        "C4",
                        "statuses",
                        List.of(first.statusCode(), repeated.statusCode()),
                        "committed",
                        committed,
                        "persisted",
                        persisted,
                        "conflictBody",
                        repeated.body()));
    }

    @Test
    void shiftScopedMissingHttpCloseCannotDiscloseOrMutateAnotherScope() throws Exception {
        seedShift(tenant, branch, shift);
        var before = closingData(shift);
        var outcomes = new ArrayList<Map<String, Object>>();
        for (UUID[] scope :
                List.of(
                        new UUID[] {UUID.randomUUID(), branch, shift},
                        new UUID[] {tenant, UUID.randomUUID(), shift},
                        new UUID[] {tenant, branch, UUID.randomUUID()})) {
            var response = closeHttp(scope[0], scope[1], scope[2], UUID.randomUUID(), 222);
            assertThat(response.statusCode()).isEqualTo(404);
            var body = json.readTree(response.body());
            assertThat(body.path("message").asText()).isEqualTo("Shift not found");
            assertThat(body.path("success").asBoolean()).isFalse();
            assertThat(body.path("code").asInt()).isEqualTo(404);
            assertThat(body.path("data").isMissingNode() || body.path("data").isNull()).isTrue();
            assertThat(closingData(shift)).isEqualTo(before);
            outcomes.add(
                    Map.of(
                            "tenant",
                            scope[0],
                            "branch",
                            scope[1],
                            "shift",
                            scope[2],
                            "status",
                            response.statusCode(),
                            "body",
                            response.body()));
        }
        writeCloseCase(
                "C5-scope-missing",
                Map.of(
                        "case",
                        "C5",
                        "requests",
                        outcomes,
                        "before",
                        before,
                        "after",
                        closingData(shift)));
    }

    @Test
    void shiftIndependentOtherScopeClosesBeforeHeldCloseCommits() throws Exception {
        seedShift(tenant, branch, shift);
        UUID tenantB = UUID.randomUUID(), branchB = UUID.randomUUID(), shiftB = UUID.randomUUID();
        seedShift(tenantB, branchB, shiftB);
        UUID actorA = UUID.randomUUID(), actorB = UUID.randomUUID();
        var held = new ShiftProbe(ShiftMode.COMMIT_BARRIER);
        var peer = new ShiftProbe(ShiftMode.NORMAL, tenantB, branchB);
        shiftArmed = held;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(() -> closeHttp(tenant, branch, shift, actorA, 111));
            try {
                await(held.atCommit);
                assertThat(a.isDone()).isFalse();
                shiftArmed = peer;
                var b = workers.submit(() -> closeHttp(tenantB, branchB, shiftB, actorB, 222));
                assertThat(b.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
                assertThat(a.isDone()).isFalse();
                assertThat(closingData(shift).get("status")).isEqualTo("OPEN");
                assertThat(closingData(shiftB).get("closed_by")).isEqualTo(actorB);
                peer.verify(12, false, TransactionSynchronization.STATUS_COMMITTED);
                shiftArmed = null;
                held.commitRelease.countDown();
                assertThat(a.get(20, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
                held.verify(12, false, TransactionSynchronization.STATUS_COMMITTED);
                assertThat(held.transactions.values().iterator().next().steps.getFirst().get("pid"))
                        .isNotEqualTo(
                                peer.transactions
                                        .values()
                                        .iterator()
                                        .next()
                                        .steps
                                        .getFirst()
                                        .get("pid"));
                var first = closingData(shift);
                var second = closingData(shiftB);
                assertThat(first.get("closed_by")).isEqualTo(actorA);
                assertThat(second.get("closed_by")).isEqualTo(actorB);
                assertThat((BigDecimal) first.get("actual_cash_balance"))
                        .isEqualByComparingTo("111");
                assertThat((BigDecimal) second.get("actual_cash_balance"))
                        .isEqualByComparingTo("222");
                var observations =
                        Map.of(
                                "case",
                                "C6",
                                "peerCommittedWhileFirstHeldBeforeCommit",
                                true,
                                "first",
                                first,
                                "otherScope",
                                second,
                                "statuses",
                                List.of(200, 200));
                held.write("C6-independent-held", observations);
                peer.write("C6-independent-peer", observations);
            } finally {
                held.release();
                peer.release();
                shiftArmed = null;
            }
        }
    }
}
