package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
        String url = System.getenv("CASHFLOW_TEST_JDBC_URL"),
                user = System.getenv("CASHFLOW_TEST_DB_USER"),
                password = System.getenv("CASHFLOW_TEST_DB_PASSWORD");
        if (url == null
                || !url.matches(
                        "jdbc:postgresql://(127[.]0[.]0[.]1|localhost):[0-9]+/cashflow_order_test")
                || user == null
                || password == null)
            throw new IllegalStateException("Isolated Cashflow QA configuration required");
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
                new SpringApplicationBuilder(CashflowServiceApplication.class)
                        .run(
                                "--server.port=0",
                                "--spring.datasource.url=" + url + "?currentSchema=" + schema,
                                "--spring.datasource.username=" + role,
                                "--spring.datasource.password=" + runtimePassword,
                                "--spring.flyway.enabled=false",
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
        root.execute("TRUNCATE " + schema + ".cashflow_inbox," + schema + ".cashbook_entries," + schema + ".cash_shifts");
    }

    @AfterAll
    static void stop() {
        if (client != null) client.close();
        if (app != null) app.close();
        if (root != null && schema != null) {
            root.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            root.execute("DROP ROLE IF EXISTS " + role);
        }
        if (admin != null) admin.close();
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
            for (var p : changed)
                assertThat(post(p).statusCode())
                        .as("event/payment content conflict")
                        .isEqualTo(409);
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
            for (var future : futures) assertThat(future.get(30, TimeUnit.SECONDS)).isEqualTo(200);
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
        for (String amount : List.of("0", "-1", "1.5", "100000000000000"))
            assertThat(post(payment("CASH", amount)).statusCode()).isEqualTo(400);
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
        root.update("INSERT INTO " + schema + ".cash_shifts(shift_id,tenant_id,branch_id,opened_by) VALUES (?,?,?,?)",
                id, rowTenant, rowBranch, UUID.randomUUID());
    }

    private static HttpRequest.Builder shiftRequest(String path, String userRole, UUID scopedTenant, UUID scopedBranch) {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(15))
                .header("X-Tenant-Id", scopedTenant.toString())
                .header("X-Branch-Id", scopedBranch.toString());
        if (userRole != null) {
            request.header("X-Internal-Secret", secret)
                    .header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Role", userRole);
        }
        return request;
    }

    @Test
    void anonymousShiftReadCannotSelectTenantAndBranch() throws Exception {
        seedShift(tenant, branch, shift);
        var response = client.send(shiftRequest("/api/v1/shifts/current", null, tenant, branch).GET().build(),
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
            var response = client.send(shiftRequest("/api/v1/shifts/current?tenantId=" + otherTenant + "&branchId=" + otherBranch,
                    userRole, tenant, branch).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(json.readTree(response.body()).at("/data/shiftId").asText()).isEqualTo(shift.toString());
        }
        var denied = shiftRequest("/api/v1/shifts/current", "CASHIER", otherTenant, otherBranch)
                .setHeader("X-Internal-Secret", "wrong-qa-secret");
        assertThat(client.send(denied.GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cash_shifts", Integer.class)).isZero();
        tx.execute(status -> {
            jdbc.queryForObject("select set_config('app.tenant_id',?,true)", String.class, tenant.toString());
            jdbc.queryForObject("select set_config('app.branch_id',?,true)", String.class, branch.toString());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM cash_shifts", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM cash_shifts WHERE tenant_id=? OR branch_id=?",
                    Integer.class, otherTenant, otherBranch)).isZero();
            return null;
        });
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema + ".cash_shifts", Integer.class)).isEqualTo(3);
    }

    @Test
    void waiterReadCannotOpenOrCloseShifts() throws Exception {
        seedShift(tenant, branch, shift);
        assertThat(client.send(shiftRequest("/api/v1/shifts/current", "WAITER", tenant, branch).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        var open = shiftRequest("/api/v1/shifts/open", "WAITER", tenant, UUID.randomUUID())
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}"));
        var close = shiftRequest("/api/v1/shifts/" + shift + "/close", "WAITER", tenant, branch)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("actualCashBalance", 0))));
        assertThat(client.send(open.build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        assertThat(client.send(close.build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema + ".cash_shifts", Integer.class)).isEqualTo(1);
        assertThat(root.queryForObject("SELECT status FROM " + schema + ".cash_shifts WHERE shift_id=?", String.class, shift)).isEqualTo("OPEN");
        assertThat(count("cashbook_entries")).isZero();
        assertThat(count("cashflow_inbox")).isZero();
    }

    @Test
    void existingOperatorOpenCloseAndInternalVerifyRemainCompatible() throws Exception {
        for (String userRole : List.of("OWNER", "MANAGER", "CASHIER")) {
            UUID activeBranch = UUID.randomUUID();
            var open = shiftRequest("/api/v1/shifts/open", userRole, tenant, activeBranch)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}"));
            var opened = client.send(open.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(opened.statusCode()).isEqualTo(200);
            UUID id = UUID.fromString(json.readTree(opened.body()).at("/data/shiftId").asText());
            var verify = HttpRequest.newBuilder(URI.create(base + "/internal/cashflow/verify-shift"))
                    .timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json")
                    .header("X-Internal-Secret", secret).header("X-Tenant-Id", tenant.toString())
                    .header("X-Branch-Id", activeBranch.toString())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("shiftId", id))));
            assertThat(client.send(verify.build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
            var close = shiftRequest("/api/v1/shifts/" + id + "/close", userRole, tenant, activeBranch)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("actualCashBalance", 0))));
            assertThat(client.send(close.build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
            assertThat(root.queryForObject("SELECT status FROM " + schema + ".cash_shifts WHERE shift_id=?", String.class, id)).isEqualTo("CLOSED");
        }
    }
}
