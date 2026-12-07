package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.order.OrderServiceApplication;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.integration.OrderHttpDependencies;
import com.bf.order.persistence.OrderRepository;
import com.bf.order.security.OrderScope;
import com.bf.order.service.OrderOutbox;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Financial integration only. No Gateway, Catalog, Kitchen, Table or Inventory acceptance is
 * claimed.
 */
class OrderCashflowPostgresTest {
    record Database(
            HikariDataSource admin,
            JdbcTemplate root,
            String schema,
            String role,
            String password,
            String url) {}

    static Database orders, cashflow;
    static ConfigurableApplicationContext orderApp, cashflowApp;
    static HttpClient client;
    static HttpClient proxyClient;
    static HttpServer ackProxy;
    static volatile boolean dropAck = true;
    static String orderBase;
    static final UUID tenant = UUID.randomUUID(),
            branch = UUID.randomUUID(),
            actor = UUID.randomUUID();
    static final OrderScope scope = new OrderScope(tenant, branch, actor, OrderScope.Role.CASHIER);
    static final String gatewaySecret = "qa-order-financial-gateway",
            cashflowSecret = "qa-cashflow-financial-target";
    static final JsonMapper json = JsonMapper.builder().findAndAddModules().build();

    static Database database(String prefix, String database, String service) {
        String url = System.getenv(prefix + "_TEST_JDBC_URL"),
                user = System.getenv(prefix + "_TEST_DB_USER"),
                password = System.getenv(prefix + "_TEST_DB_PASSWORD");
        if (url == null
                || !url.matches(
                        "jdbc:postgresql://(127[.]0[.]0[.]1|localhost):[0-9]+/" + database)) {
            throw new IllegalStateException("Isolated financial integration database required");
        }
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(2);
        var admin = new HikariDataSource(config);
        var root = new JdbcTemplate(admin);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String schema = "financial_" + suffix, role = "financial_" + suffix;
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
            throw new IllegalStateException("Cannot create financial integration runtime role");
        }
        // Both services are on this suite's classpath. Select each service's real migration
        // directory explicitly.
        var location =
                Path.of("..", service, "src/main/resources/db/migration")
                        .toAbsolutePath()
                        .normalize();
        Flyway.configure()
                .dataSource(admin)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("filesystem:" + location)
                .load()
                .migrate();
        root.execute("GRANT USAGE ON SCHEMA " + schema + " TO " + role);
        root.execute(
                "GRANT SELECT,INSERT,UPDATE,DELETE ON ALL TABLES IN SCHEMA "
                        + schema
                        + " TO "
                        + role);
        root.execute("GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA " + schema + " TO " + role);
        return new Database(admin, root, schema, role, runtimePassword, url);
    }

    static List<String> properties(Database db) {
        return new ArrayList<>(
                List.of(
                        "--server.port=0",
                        "--spring.datasource.url=" + db.url() + "?currentSchema=" + db.schema(),
                        "--spring.datasource.username=" + db.role(),
                        "--spring.datasource.password=" + db.password(),
                        "--spring.flyway.enabled=false",
                        "--logging.level.root=WARN"));
    }

    @BeforeAll
    static void start() {
        cashflow = database("CASHFLOW", "cashflow_order_test", "cashflow-service");
        var cashProps = properties(cashflow);
        cashProps.add("--cashflow.order-secret=" + cashflowSecret);
        cashProps.add("--cashflow.inventory-secret=qa-expense-target");
        cashflowApp =
                new SpringApplicationBuilder(CashflowServiceApplication.class)
                        .run(cashProps.toArray(String[]::new));
        proxyClient = HttpClient.newHttpClient();
        try {
            ackProxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ackProxy.createContext(
                    "/receive",
                    exchange -> {
                        try {
                            var request =
                                    HttpRequest.newBuilder(
                                            URI.create(
                                                    "http://127.0.0.1:"
                                                            + cashflowApp
                                                                    .getEnvironment()
                                                                    .getProperty(
                                                                            "local.server.port")
                                                            + "/internal/cashflow/receive"));
                            for (var name :
                                    List.of(
                                            "Content-Type",
                                            "X-Internal-Secret",
                                            "X-Tenant-Id",
                                            "X-Branch-Id")) {
                                var value = exchange.getRequestHeaders().getFirst(name);
                                if (value != null) {
                                    request.header(name, value);
                                }
                            }
                            var response =
                                    proxyClient.send(
                                            request.POST(
                                                            HttpRequest.BodyPublishers.ofByteArray(
                                                                    exchange.getRequestBody()
                                                                            .readAllBytes()))
                                                    .build(),
                                            HttpResponse.BodyHandlers.ofByteArray());
                            if (response.statusCode() == 200 && dropAck) {
                                return;
                            } // Commit happened; deliberately lose the HTTP response.
                            exchange.sendResponseHeaders(
                                    response.statusCode(), response.body().length);
                            exchange.getResponseBody().write(response.body());
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            throw new IOException(ex);
                        } finally {
                            exchange.close();
                        }
                    });
            ackProxy.start();
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot start lost-ACK transport fixture", ex);
        }
        orders = database("ORDER", "order_us19_test", "order-service");
        var orderProps = properties(orders);
        orderProps.addAll(
                List.of(
                        "--order.gateway-secret=" + gatewaySecret,
                        "--order.job-scopes=" + tenant + ":" + branch,
                        "--order.outbox.authorities=",
                        "--order.contact-cleanup.authorities=",
                        "--order.dependencies.cashflow.secret=" + cashflowSecret,
                        "--order.dependencies.cashflow.verify-shift-url=http://127.0.0.1:"
                                + cashflowApp.getEnvironment().getProperty("local.server.port")
                                + "/internal/cashflow/verify-shift",
                        "--order.dependencies.cashflow.receive-url=http://127.0.0.1:"
                                + ackProxy.getAddress().getPort()
                                + "/receive"));
        orderApp =
                new SpringApplicationBuilder(OrderServiceApplication.class)
                        .run(orderProps.toArray(String[]::new));
        orderBase =
                "http://127.0.0.1:" + orderApp.getEnvironment().getProperty("local.server.port");
        client = HttpClient.newHttpClient();
    }

    @AfterAll
    static void stop() {
        if (client != null) {
            client.close();
        }
        if (orderApp != null) {
            orderApp.close();
        }
        if (ackProxy != null) {
            ackProxy.stop(0);
        }
        if (proxyClient != null) {
            proxyClient.close();
        }
        if (cashflowApp != null) {
            cashflowApp.close();
        }
        for (var db : new Database[] {orders, cashflow}) {
            if (db != null) {
                db.root().execute("DROP SCHEMA IF EXISTS " + db.schema() + " CASCADE");
                db.root().execute("DROP ROLE IF EXISTS " + db.role());
                db.admin().close();
            }
        }
    }

    static HttpResponse<String> pay(UUID id, int version, String key, String method, String amount)
            throws Exception {
        String body =
                "{\"paymentMethod\":\""
                        + method
                        + "\",\"amount\":"
                        + amount
                        + ",\"transactionReference\":\"qa-manual\"}";
        return client.send(
                HttpRequest.newBuilder(URI.create(orderBase + "/api/v1/orders/" + id + "/pay"))
                        .header("Content-Type", "application/json")
                        .header("X-Internal-Secret", gatewaySecret)
                        .header("X-Tenant-Id", tenant.toString())
                        .header("X-Branch-Id", branch.toString())
                        .header("X-User-Id", actor.toString())
                        .header("X-User-Role", "CASHIER")
                        .header("If-Match", "\"" + version + "\"")
                        .header("Idempotency-Key", key)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static void relayPayments() {
        OrderScopeContext.call(
                scope,
                () -> {
                    var outbox = orderApp.getBean(OrderOutbox.class);
                    for (int n = 0; n < 20; n++) {
                        var leased = outbox.claim();
                        if (leased == null) {
                            break;
                        }
                        if ("CASHFLOW".equals(leased.target())) {
                            outbox.deliver(leased);
                        }
                        // Table projection is outside this suite; it is neither delivered nor
                        // falsely ACKed.
                    }
                    return null;
                });
    }

    @Test
    void realOrderPayAndOutboxDeliverBothPaymentsToRealCashflowAndReplayDoesNotDuplicate()
            throws Exception {
        var shift =
                cashflowApp
                        .getBean(CashShiftService.class)
                        .openShift(tenant, branch, actor, BigDecimal.ZERO);
        UUID orderId = UUID.randomUUID(), variant = UUID.randomUUID();
        // Seed only an unpaid sale fixture. No Catalog/Table owner is mocked or claimed verified.
        var ready =
                OrderScopeContext.call(
                        scope,
                        () -> {
                            var repo = orderApp.getBean(OrderRepository.class);
                            var order =
                                    new Order(
                                            orderId,
                                            tenant,
                                            branch,
                                            new Order.OpenShift(
                                                    shift.shiftId(), tenant, branch, "OPEN"),
                                            UUID.randomUUID(),
                                            actor,
                                            Instant.now(),
                                            Order.Source.POS);
                            var stored = repo.create(order);
                            order.add(
                                    new Order.Item(
                                            UUID.randomUUID(),
                                            new Order.Quote(
                                                    variant,
                                                    new BigDecimal("100000"),
                                                    new BigDecimal("8"),
                                                    UUID.randomUUID(),
                                                    "qa-sale",
                                                    Instant.now(),
                                                    List.of()),
                                            1,
                                            null,
                                            Order.Progress.DRAFT,
                                            actor,
                                            Instant.now()));
                            return repo.save(stored, stored.version());
                        });
        var first = pay(orderId, ready.version(), "bridge-a", "CASH", "40000");
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        var firstView = json.readTree(first.body()).at("/data/order");
        assertThat(firstView.path("paidTotal").decimalValue()).isEqualByComparingTo("40000");
        assertThat(firstView.path("holdsTable").asBoolean()).isTrue();
        relayPayments();
        assertThat(
                        cashflow.root()
                                .queryForObject(
                                        "SELECT sum(amount) FROM "
                                                + cashflow.schema()
                                                + ".cashbook_entries",
                                        BigDecimal.class))
                .isEqualByComparingTo("40000");
        assertThat(
                        orders.root()
                                .queryForList(
                                        "SELECT last_error,acknowledged_at FROM "
                                                + orders.schema()
                                                + ".order_outbox WHERE target='CASHFLOW'"))
                .hasSize(1)
                .allSatisfy(
                        row -> {
                            assertThat(row.get("last_error")).isNotNull();
                            assertThat(row.get("acknowledged_at")).isNull();
                        });
        dropAck = false;
        // Advance only QA outbox scheduling, never payments or cashbook history.
        orders.root()
                .update(
                        "UPDATE "
                                + orders.schema()
                                + ".order_outbox SET next_attempt_at=CURRENT_TIMESTAMP WHERE"
                                + " target='CASHFLOW'");
        relayPayments();
        assertThat(
                        orders.root()
                                .queryForList(
                                        "SELECT target,last_error,acknowledged_at FROM "
                                                + orders.schema()
                                                + ".order_outbox WHERE target='CASHFLOW'"))
                .allSatisfy(
                        row -> {
                            assertThat(row.get("last_error")).isNull();
                            assertThat(row.get("acknowledged_at")).isNotNull();
                        });
        assertThat(
                        cashflow.root()
                                .queryForObject(
                                        "SELECT sum(amount) FROM "
                                                + cashflow.schema()
                                                + ".cashbook_entries",
                                        BigDecimal.class))
                .isEqualByComparingTo("40000");
        var second = pay(orderId, firstView.path("version").asInt(), "bridge-b", "CARD", "60000");
        assertThat(second.statusCode()).isEqualTo(200);
        var secondView = json.readTree(second.body()).at("/data/order");
        assertThat(secondView.path("paidTotal").decimalValue()).isEqualByComparingTo("100000");
        assertThat(secondView.path("status").asText()).isEqualTo("PAID");
        assertThat(secondView.path("holdsTable").asBoolean()).isTrue();
        relayPayments();
        assertThat(pay(orderId, ready.version(), "bridge-a", "CASH", "40000").statusCode())
                .isEqualTo(200);
        // Also verify exact persisted wire replays after successful delivery.
        var payloads =
                orders.root()
                        .queryForList(
                                "SELECT payload::text FROM "
                                        + orders.schema()
                                        + ".order_outbox WHERE target='CASHFLOW'",
                                String.class);
        OrderScopeContext.call(
                scope,
                () -> {
                    for (var payload : payloads) {
                        orderApp.getBean(OrderHttpDependencies.class).deliver("CASHFLOW", payload);
                    }
                    return null;
                });
        assertThat(
                        orders.root()
                                .queryForObject(
                                        "SELECT count(*) FROM "
                                                + orders.schema()
                                                + ".order_payments",
                                        Integer.class))
                .isEqualTo(2);
        assertThat(
                        cashflow.root()
                                .queryForObject(
                                        "SELECT count(*) FROM "
                                                + cashflow.schema()
                                                + ".cashbook_entries",
                                        Integer.class))
                .isEqualTo(2);
        assertThat(
                        cashflow.root()
                                .queryForObject(
                                        "SELECT sum(amount) FROM "
                                                + cashflow.schema()
                                                + ".cashbook_entries",
                                        BigDecimal.class))
                .isEqualByComparingTo("100000");
        var paidIds =
                orders.root()
                        .queryForList(
                                "SELECT payment_id FROM " + orders.schema() + ".order_payments",
                                UUID.class);
        assertThat(
                        cashflow.root()
                                .queryForList(
                                        "SELECT source_id FROM "
                                                + cashflow.schema()
                                                + ".cashbook_entries",
                                        UUID.class))
                .containsExactlyInAnyOrderElementsOf(paidIds);
        assertThat(
                        orders.root()
                                .queryForObject(
                                        "SELECT count(*) FROM "
                                                + orders.schema()
                                                + ".order_outbox WHERE target='CASHFLOW' AND"
                                                + " acknowledged_at IS NOT NULL",
                                        Integer.class))
                .isEqualTo(2);
        var release =
                client.send(
                        HttpRequest.newBuilder(
                                        URI.create(
                                                orderBase
                                                        + "/api/v1/orders/"
                                                        + orderId
                                                        + "/release-table"))
                                .header("X-Internal-Secret", gatewaySecret)
                                .header("X-Tenant-Id", tenant.toString())
                                .header("X-Branch-Id", branch.toString())
                                .header("X-User-Id", actor.toString())
                                .header("X-User-Role", "CASHIER")
                                .header(
                                        "If-Match",
                                        "\"" + secondView.path("version").asInt() + "\"")
                                .header("Idempotency-Key", "bridge-release")
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(release.statusCode()).as(release.body()).isEqualTo(200);
        var releasedView = json.readTree(release.body()).at("/data/order");
        assertThat(releasedView.path("holdsTable").asBoolean()).isFalse();
        assertThat(releasedView.path("paidTotal")).isEqualTo(secondView.path("paidTotal"));
        assertThat(releasedView.path("totals")).isEqualTo(secondView.path("totals"));
        assertThat(releasedView.path("payments")).isEqualTo(secondView.path("payments"));
        relayPayments();
        assertThat(
                        orders.root()
                                .queryForObject(
                                        "SELECT count(*) FROM "
                                                + orders.schema()
                                                + ".order_outbox WHERE target='CASHFLOW'",
                                        Integer.class))
                .isEqualTo(2);
        assertThat(
                        cashflow.root()
                                .queryForObject(
                                        "SELECT count(*) FROM "
                                                + cashflow.schema()
                                                + ".cashbook_entries",
                                        Integer.class))
                .isEqualTo(2);
        exportReconciliation();
    }

    static void exportReconciliation() throws Exception {
        var output = System.getProperty("financial.reconciliation.output");
        if (output == null) {
            return;
        }
        var directory = Path.of(output);
        if (!Files.isDirectory(directory)) {
            throw new IllegalStateException("Existing QA output directory required");
        }
        var payments =
                orders.root()
                        .queryForList(
                                "SELECT payment_id::text AS \"paymentId\",tenant_id::text AS"
                                    + " \"tenantId\",branch_id::text AS"
                                    + " \"branchId\",p.order_id::text AS"
                                    + " \"orderId\",o.shift_id::text AS \"shiftId\",payment_method"
                                    + " AS \"paymentMethod\",amount FROM "
                                        + orders.schema()
                                        + ".order_payments p JOIN "
                                        + orders.schema()
                                        + ".orders o USING (tenant_id,branch_id,order_id) WHERE"
                                        + " p.status='COMPLETED'");
        var receipts =
                cashflow.root()
                        .queryForList(
                                "SELECT e.source_id::text AS \"paymentId\",e.tenant_id::text AS"
                                        + " \"tenantId\",e.branch_id::text AS"
                                        + " \"branchId\",i.payload->>'orderId' AS"
                                        + " \"orderId\",e.shift_id::text AS"
                                        + " \"shiftId\",i.payload->>'paymentMethod' AS"
                                        + " \"paymentMethod\",e.amount FROM "
                                        + cashflow.schema()
                                        + ".cashbook_entries e JOIN "
                                        + cashflow.schema()
                                        + ".cashflow_inbox i ON i.event_id=e.event_id AND"
                                        + " i.tenant_id=e.tenant_id AND i.branch_id=e.branch_id"
                                        + " WHERE e.source_type='ORDER_PAYMENT'");
        Files.writeString(
                directory.resolve("order-payments.json"), json.writeValueAsString(payments));
        Files.writeString(directory.resolve("cashbook.json"), json.writeValueAsString(receipts));
    }
}
