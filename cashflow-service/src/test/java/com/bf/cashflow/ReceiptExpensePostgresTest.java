package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import com.bf.common.exception.ConflictException;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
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

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

@EnabledIfEnvironmentVariable(
        named = "INVENTORY_TEST_JDBC_URL",
        matches = ".*[/]inventory_us40_test([?].*)?")
class ReceiptExpensePostgresTest {
    static final JsonMapper JSON = JsonMapper.builder().findAndAddModules().build();
    static final String CONFLICT = "Expense payload conflicts with original receipt";
    static final String INTEGRITY =
            "Database constraint violation: duplicate record or invalid reference";
    static OwnedRuntime owned;
    static volatile Probe armed;
    static String caseName;
    static final AtomicInteger sequence = new AtomicInteger();

    @BeforeEach
    void nameCase(TestInfo info) {
        caseName = info.getTestMethod().orElseThrow().getName();
        sequence.set(0);
    }

    static HikariDataSource admin, runtime;
    static JdbcTemplate jdbc, adminJdbc;
    static TransactionTemplate tx;
    static String schema, role;
    static ReceiptExpenseService service;

    @BeforeAll
    static void start() throws Exception {
        owned = new OwnedRuntime(4, false);
        admin = owned.admin;
        runtime = owned.runtime;
        jdbc = owned.jdbc;
        adminJdbc = owned.adminJdbc;
        tx = owned.tx;
        service = owned.service;
        schema = owned.schema;
        role = owned.role;
    }

    @AfterEach
    void releaseProbe() {
        Probe probe = armed;
        armed = null;
        if (probe != null) {
            probe.release.countDown();
        }
    }

    @AfterAll
    static void stop() throws Exception {
        if (owned != null) {
            owned.close();
        }
    }

    @Test
    void atLeastOnceExpenseCreatesOnlyOneImmutableEntryAndConflictsAreRejected() {
        var event =
                new ReceiptExpenseService.Expense(
                        1,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "CASH",
                        new BigDecimal("100"));
        tx.execute(
                s -> {
                    service.receive(event);
                    return null;
                });
        tx.execute(
                s -> {
                    service.receive(event);
                    return null;
                });
        var redelivery =
                new ReceiptExpenseService.Expense(
                        1,
                        UUID.randomUUID(),
                        event.tenantId(),
                        event.branchId(),
                        event.receiptId(),
                        "CASH",
                        new BigDecimal("100"));
        tx.execute(
                s -> {
                    service.receive(redelivery);
                    return null;
                });
        tx.execute(
                s -> {
                    jdbc.queryForObject(
                            "select set_config('app.tenant_id',?,true)",
                            String.class,
                            event.tenantId().toString());
                    jdbc.queryForObject(
                            "select set_config('app.branch_id',?,true)",
                            String.class,
                            event.branchId().toString());
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from cashbook_entries where"
                                                    + " source_id=?",
                                            Long.class,
                                            event.receiptId()))
                            .isEqualTo(1);
                    return null;
                });
        assertThat(jdbc.queryForObject("select count(*) from cashbook_entries", Long.class))
                .isZero();
        var conflict =
                new ReceiptExpenseService.Expense(
                        1,
                        UUID.randomUUID(),
                        event.tenantId(),
                        event.branchId(),
                        event.receiptId(),
                        "BANK",
                        new BigDecimal("101"));
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            service.receive(conflict);
                                            return null;
                                        }))
                .hasMessageContaining("conflicts");
    }

    @Test
    void rollbackDoesNotCommitReceiptExpense() {
        var event =
                new ReceiptExpenseService.Expense(
                        1,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "BANK",
                        new BigDecimal("50"));
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            service.receive(event);
                                            throw new IllegalStateException(
                                                    "failure before commit");
                                        }))
                .isInstanceOf(IllegalStateException.class);
        tx.execute(
                s -> {
                    jdbc.queryForObject(
                            "select set_config('app.tenant_id',?,true)",
                            String.class,
                            event.tenantId().toString());
                    jdbc.queryForObject(
                            "select set_config('app.branch_id',?,true)",
                            String.class,
                            event.branchId().toString());
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from cashbook_entries", Long.class))
                            .isZero();
                    return null;
                });
    }

    static ReceiptExpenseService.Expense expense(String fund, String amount) {
        return new ReceiptExpenseService.Expense(
                1, id(), id(), id(), id(), fund, new BigDecimal(amount));
    }

    static UUID id() {
        return UUID.nameUUIDFromBytes(
                (caseName + ":" + sequence.incrementAndGet()).getBytes(StandardCharsets.UTF_8));
    }

    static ReceiptExpenseService.Expense copy(
            ReceiptExpenseService.Expense a,
            UUID event,
            UUID tenant,
            UUID branch,
            UUID receipt,
            String fund,
            String amount) {
        return new ReceiptExpenseService.Expense(
                1, event, tenant, branch, receipt, fund, new BigDecimal(amount));
    }

    static void scope(JdbcTemplate template, ReceiptExpenseService.Expense event) {
        template.queryForObject(
                "select set_config('app.tenant_id',?,true)",
                String.class,
                event.tenantId().toString());
        template.queryForObject(
                "select set_config('app.branch_id',?,true)",
                String.class,
                event.branchId().toString());
    }

    static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(20, TimeUnit.SECONDS)).as("bounded evidence barrier").isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted receipt evidence barrier", failure);
        }
    }

    static Path evidenceDirectory() throws Exception {
        String id = System.getenv("BF_QA_RUN_ID");
        assertThat(id).matches("[a-f0-9]{32}");
        Path path = Path.of("build", "ar22-receipt-evidence", id);
        Files.createDirectories(path);
        return path;
    }

    static Map<String, Object> stable(HttpResponse<String> response) throws Exception {
        Map<String, Object> body = JSON.readValue(response.body(), Map.class);
        Object timestamp = body.remove("timestamp");
        String timestampType;
        if (timestamp instanceof String value) {
            Instant.parse(value);
            timestampType = "ISO_INSTANT_STRING";
        } else {
            // The shared auth filter uses Jackson2; controller/advice use the Boot Jackson3 mapper.
            assertThat(timestamp).isInstanceOf(Number.class);
            double seconds = ((Number) timestamp).doubleValue();
            assertThat(Double.isFinite(seconds)).isTrue();
            assertThat(Math.abs(Instant.now().getEpochSecond() - seconds)).isLessThan(60);
            timestampType = "EPOCH_SECONDS_NUMBER";
        }
        return Map.of(
                "status", response.statusCode(), "timestampType", timestampType, "body", body);
    }

    static void status(HttpResponse<String> response, int code, String message) throws Exception {
        assertThat(response.statusCode()).isEqualTo(code);
        var body = JSON.readTree(response.body());
        assertThat(body.path("success").asBoolean()).isEqualTo(code == 200);
        assertThat(body.path("code").asInt()).isEqualTo(code);
        assertThat(body.path("message").asText()).isEqualTo(message);
        assertThat(body.has("data")).isFalse();
        stable(response);
    }

    static Probe arm(Mode mode) {
        Probe probe = new Probe(mode);
        armed = probe;
        return probe;
    }

    static void record(
            String name, OwnedRuntime context, Probe probe, Map<String, Object> observations)
            throws Exception {
        var data = new LinkedHashMap<String, Object>();
        data.put("scenario", name);
        data.put("observations", observations);
        data.put("runtime", context.facts());
        data.put("transactions", probe == null ? List.of() : probe.facts());
        data.put("sqlFailures", probe == null ? List.of() : probe.failures);
        data.put("freshRealPostgreSQL", true);
        data.put("physicalCommitAmbiguityCertified", false);
        Files.writeString(
                evidenceDirectory().resolve(name + ".json"),
                JSON.writerWithDefaultPrettyPrinter().writeValueAsString(data));
    }

    enum Mode {
        NONE,
        HOLD_COMMIT,
        AFTER_WRITE,
        BEFORE_COMMIT
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class EvidenceConfiguration {
        @Bean
        static BeanPostProcessor receiptJdbcObserver() {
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
                                                Probe probe = armed;
                                                String sql =
                                                        invocation.getArguments().length > 0
                                                                        && invocation.getArgument(0)
                                                                                instanceof
                                                                                String value
                                                                ? value
                                                                : "";
                                                if (probe != null) {
                                                    probe.before(sql);
                                                }
                                                try {
                                                    Object result = invocation.callRealMethod();
                                                    if (probe != null) {
                                                        probe.after(
                                                                sql,
                                                                invocation.getRawArguments(),
                                                                template.getDataSource(),
                                                                result);
                                                    }
                                                    return result;
                                                } catch (Throwable failure) {
                                                    if (probe != null) {
                                                        probe.failure(sql, failure);
                                                    }
                                                    throw failure;
                                                }
                                            }));
                }
            };
        }
    }

    static class TransactionFacts {
        final Connection connection;
        final List<Map<String, Object>> steps = new ArrayList<>();
        final CountDownLatch completed = new CountDownLatch(1);
        volatile int completion = -1;
        volatile boolean scopeCleared, failed;

        TransactionFacts(Connection connection) {
            this.connection = connection;
        }

        Map<String, Object> snapshot() {
            return Map.of("steps", steps, "completion", completion, "scopeCleared", scopeCleared);
        }
    }

    static class Probe {
        final Mode mode;
        final ConcurrentMap<Long, TransactionFacts> transactions = new ConcurrentHashMap<>();
        final ConcurrentMap<Long, TransactionFacts> active = new ConcurrentHashMap<>();
        final AtomicLong serial = new AtomicLong();
        final AtomicReference<TransactionFacts> leader = new AtomicReference<>();
        final CountDownLatch atCommit = new CountDownLatch(1), release = new CountDownLatch(1);
        final CountDownLatch waiterAtLock = new CountDownLatch(1);
        final List<Map<String, Object>> failures = new CopyOnWriteArrayList<>();

        Probe(Mode mode) {
            this.mode = mode;
        }

        String step(String sql) {
            String s = sql.toLowerCase(Locale.ROOT).strip();
            if (s.startsWith("select rolsuper")) {
                return "role";
            }
            if (s.contains("set_config('app.tenant_id'")) {
                return "tenant";
            }
            if (s.contains("set_config('app.branch_id'")) {
                return "branch";
            }
            if (s.contains("pg_advisory_xact_lock")) {
                return "lock";
            }
            if (s.startsWith("select branch_id,fund,amount from cashbook_entries")) {
                return "read";
            }
            if (s.startsWith("insert into cashbook_entries")) {
                return "write";
            }
            return "";
        }

        void before(String sql) {
            var facts = active.get(Thread.currentThread().threadId());
            if (step(sql).equals("lock") && facts != null && facts != leader.get()) {
                waiterAtLock.countDown();
            }
        }

        void failure(String sql, Throwable error) {
            if (step(sql).isEmpty()) {
                return;
            }
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException nativeFailure) {
                    String constraint = "";
                    try {
                        Object server =
                                nativeFailure
                                        .getClass()
                                        .getMethod("getServerErrorMessage")
                                        .invoke(nativeFailure);
                        if (server != null) {
                            constraint =
                                    Objects.toString(
                                            server.getClass()
                                                    .getMethod("getConstraint")
                                                    .invoke(server),
                                            "");
                        }
                    } catch (ReflectiveOperationException unsupported) {
                        // The driver is runtimeOnly; native SQLException SQLSTATE remains
                        // available.
                    }
                    var result =
                            Map.<String, Object>of(
                                    "step",
                                    step(sql),
                                    "springException",
                                    error.getClass().getName(),
                                    "sqlState",
                                    Objects.toString(nativeFailure.getSQLState(), ""),
                                    "constraint",
                                    constraint);
                    if (!failures.contains(result)) {
                        failures.add(result);
                    }
                    return;
                }
            }
        }

        String boundLockKey(Object[] arguments) {
            for (Object argument : arguments) {
                if (argument instanceof String value
                        && value.matches("[0-9a-f-]{36}:[0-9a-f-]{36}")) {
                    return value;
                }
                if (argument instanceof Object[] nested) {
                    String key = boundLockKey(nested);
                    if (!key.isEmpty()) {
                        return key;
                    }
                }
            }
            return "";
        }

        synchronized void after(String sql, Object[] args, DataSource ds, Object result)
                throws SQLException {
            String step = step(sql);
            if (step.isEmpty()) {
                return;
            }
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(TransactionSynchronizationManager.hasResource(ds)).isTrue();
            Connection bound = DataSourceUtils.getConnection(ds);
            long thread = Thread.currentThread().threadId();
            TransactionFacts facts = active.get(thread);
            if (facts == null) {
                facts = new TransactionFacts(bound);
                active.put(thread, facts);
                transactions.put(serial.incrementAndGet(), facts);
                leader.compareAndSet(null, facts);
                TransactionFacts captured = facts;
                TransactionSynchronizationManager.registerSynchronization(
                        new TransactionSynchronization() {
                            @Override
                            public void beforeCommit(boolean readOnly) {
                                if (captured == leader.get() && mode == Mode.HOLD_COMMIT) {
                                    atCommit.countDown();
                                    await(release);
                                }
                                if (captured == leader.get() && mode == Mode.BEFORE_COMMIT) {
                                    throw new IllegalStateException(
                                            "AR22 receipt owned precommit fault");
                                }
                            }

                            @Override
                            public void afterCompletion(int status) {
                                captured.completion = status;
                                try (var statement = captured.connection.createStatement();
                                        var row =
                                                statement.executeQuery(
                                                        "select"
                                                            + " nullif(current_setting('app.tenant_id',true),'')"
                                                            + " is null and"
                                                            + " nullif(current_setting('app.branch_id',true),'')"
                                                            + " is null")) {
                                    row.next();
                                    captured.scopeCleared = row.getBoolean(1);
                                } catch (SQLException failure) {
                                    throw new IllegalStateException(
                                            "Receipt cleanup observation failed", failure);
                                } finally {
                                    active.remove(thread, captured);
                                    captured.completed.countDown();
                                }
                            }
                        });
            }
            assertThat(bound).isSameAs(facts.connection);
            assertThat(bound.getAutoCommit()).isFalse();
            assertThat(bound.getTransactionIsolation())
                    .isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            if (!facts.steps.isEmpty() && facts.steps.getLast().get("step").equals(step)) {
                if (step.equals("lock") && !boundLockKey(args).isEmpty()) {
                    facts.steps.getLast().put("lockKey", boundLockKey(args));
                }
                DataSourceUtils.releaseConnection(bound, ds);
                return;
            }
            try (var statement = bound.createStatement();
                    var row =
                            statement.executeQuery(
                                    "select pg_backend_pid(),txid_current(),current_user,"
                                        + "current_setting('app.tenant_id',true),current_setting('app.branch_id',true),(select"
                                        + " rolsuper from pg_roles where"
                                        + " rolname=current_user),(select rolbypassrls from"
                                        + " pg_roles where rolname=current_user)")) {
                row.next();
                var observation = new LinkedHashMap<String, Object>();
                observation.put("step", step);
                observation.put("pid", row.getInt(1));
                observation.put("xid", row.getLong(2));
                observation.put("user", row.getString(3));
                observation.put("tenant", Objects.toString(row.getString(4), ""));
                observation.put("branch", Objects.toString(row.getString(5), ""));
                observation.put("rolsuper", row.getBoolean(6));
                observation.put("rolbypassrls", row.getBoolean(7));
                observation.put("connectionIdentity", System.identityHashCode(bound));
                observation.put("isolation", bound.getTransactionIsolation());
                observation.put("autoCommit", bound.getAutoCommit());
                if (step.equals("read") && result instanceof List<?> list) {
                    observation.put("rows", list.size());
                }
                if (step.equals("write") && result instanceof Number number) {
                    observation.put("affected", number.intValue());
                }
                if (step.equals("lock") && !boundLockKey(args).isEmpty()) {
                    observation.put("lockKey", boundLockKey(args));
                }
                facts.steps.add(observation);
            } finally {
                DataSourceUtils.releaseConnection(bound, ds);
            }
            if (step.equals("write") && mode == Mode.AFTER_WRITE && !facts.failed) {
                facts.failed = true;
                throw new IllegalStateException("AR22 receipt owned after-write fault");
            }
        }

        List<Map<String, Object>> facts() {
            for (var facts : transactions.values()) {
                await(facts.completed);
            }
            return transactions.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .map(e -> e.getValue().snapshot())
                    .toList();
        }

        void assertClean() {
            for (var facts : transactions.values()) {
                await(facts.completed);
                assertThat(facts.scopeCleared).isTrue();
                for (String key : List.of("pid", "xid", "connectionIdentity", "isolation")) {
                    assertThat(facts.steps.stream().map(s -> s.get(key)).distinct().count())
                            .isEqualTo(1);
                }
            }
        }
    }

    static class OwnedRuntime implements AutoCloseable {
        final String schema = "cash_receipt_" + UUID.randomUUID().toString().replace("-", "");
        final String role = "cash_receipt_role_" + UUID.randomUUID().toString().replace("-", "");
        final String secret = UUID.randomUUID().toString();
        final HikariDataSource admin;
        final JdbcTemplate adminJdbc;
        final ConfigurableApplicationContext app;
        final HikariDataSource runtime;
        final JdbcTemplate jdbc;
        final TransactionTemplate tx;
        final ReceiptExpenseService service;
        final HttpClient client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        final String url;
        final boolean unsafe;

        OwnedRuntime(int poolSize, boolean unsafe) throws Exception {
            this.unsafe = unsafe;
            String jdbcUrl = System.getenv("INVENTORY_TEST_JDBC_URL");
            String adminUser = System.getenv("INVENTORY_TEST_DB_USER");
            String password = UUID.randomUUID().toString();
            var config = new HikariConfig();
            config.setJdbcUrl(jdbcUrl);
            config.setUsername(adminUser);
            config.setPassword(System.getenv("INVENTORY_TEST_DB_PASSWORD"));
            config.setMaximumPoolSize(2);
            admin = new HikariDataSource(config);
            adminJdbc = new JdbcTemplate(admin);
            Flyway.configure()
                    .dataSource(admin)
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            try (var connection = admin.getConnection();
                    var statement = connection.createStatement()) {
                statement.execute(
                        "CREATE ROLE "
                                + role
                                + " LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOINHERIT"
                                + " PASSWORD '"
                                + password
                                + "'");
            } catch (SQLException failure) {
                throw new IllegalStateException("Cannot create owned Receipt QA role");
            }
            adminJdbc.execute("GRANT USAGE ON SCHEMA " + schema + " TO " + role);
            adminJdbc.execute(
                    "GRANT SELECT,INSERT ON ALL TABLES IN SCHEMA " + schema + " TO " + role);
            adminJdbc.execute(
                    "GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA " + schema + " TO " + role);
            app =
                    new SpringApplicationBuilder(
                                    CashflowServiceApplication.class, EvidenceConfiguration.class)
                            .run(
                                    "--server.port=0",
                                    "--server.address=127.0.0.1",
                                    "--spring.datasource.url="
                                            + jdbcUrl
                                            + "?currentSchema="
                                            + schema,
                                    "--spring.datasource.username=" + (unsafe ? adminUser : role),
                                    "--spring.datasource.password="
                                            + (unsafe
                                                    ? System.getenv("INVENTORY_TEST_DB_PASSWORD")
                                                    : password),
                                    "--spring.datasource.hikari.maximum-pool-size=" + poolSize,
                                    "--spring.datasource.hikari.minimum-idle=" + poolSize,
                                    "--spring.flyway.enabled=false",
                                    "--cashflow.inventory-secret=" + secret,
                                    "--cashflow.order-secret=" + secret,
                                    "--security.internal.secret-key=" + secret,
                                    "--logging.level.root=WARN");
            runtime = (HikariDataSource) app.getBean(DataSource.class);
            jdbc = app.getBean(JdbcTemplate.class);
            service = app.getBean(ReceiptExpenseService.class);
            tx = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));
            url = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            assertThat(AopUtils.isAopProxy(service)).isTrue();
            assertThat(app.getBean(PlatformTransactionManager.class))
                    .isInstanceOf(JdbcTransactionManager.class);
        }

        HttpResponse<String> post(ReceiptExpenseService.Expense event) throws Exception {
            return raw(JSON.writeValueAsString(event), secret, Map.of());
        }

        HttpResponse<String> raw(String body, String supplied, Map<String, String> headers)
                throws Exception {
            var request =
                    HttpRequest.newBuilder(URI.create(url + "/internal/receipt-expenses"))
                            .timeout(Duration.ofSeconds(30))
                            .header("Content-Type", "application/json")
                            .header("Accept", "application/json");
            if (supplied != null) {
                request.header("X-Inventory-Secret", supplied);
            }
            headers.forEach(request::header);
            return client.send(
                    request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        List<Map<String, Object>> rows(ReceiptExpenseService.Expense event) {
            return adminJdbc.query(
                    "select entry_id,tenant_id,branch_id,source_type,source_id,event_id,"
                            + "fund,direction,amount,created_at,shift_id from "
                            + schema
                            + ".cashbook_entries where tenant_id=? and"
                            + " source_type='RECEIPT_PAYMENT' and source_id=? order by entry_id",
                    (r, n) -> {
                        var row = new LinkedHashMap<String, Object>();
                        for (String name :
                                List.of(
                                        "entry_id",
                                        "tenant_id",
                                        "branch_id",
                                        "source_type",
                                        "source_id",
                                        "event_id",
                                        "fund",
                                        "direction",
                                        "amount",
                                        "created_at",
                                        "shift_id")) {
                            row.put(name, Objects.toString(r.getObject(name), "NULL"));
                        }
                        return row;
                    },
                    event.tenantId(),
                    event.receiptId());
        }

        Map<String, Object> facts() {
            return Map.of(
                    "server",
                    adminJdbc.queryForObject("select version()", String.class),
                    "transactionManager",
                    app.getBean(PlatformTransactionManager.class).getClass().getName(),
                    "dataSource",
                    runtime.getClass().getName(),
                    "role",
                    unsafe ? "OWNED_UNSAFE_CONTROL" : role,
                    "unsafeControl",
                    unsafe,
                    "poolMaximum",
                    runtime.getMaximumPoolSize(),
                    "proxy",
                    AopUtils.isAopProxy(service));
        }

        @Override
        public void close() throws Exception {
            app.close();
            client.close();
            adminJdbc.execute("DROP SCHEMA " + schema + " CASCADE");
            adminJdbc.execute("DROP ROLE " + role);
            assertThat(
                            adminJdbc.queryForObject(
                                    "select count(*) from pg_namespace where nspname=?",
                                    Long.class,
                                    schema))
                    .isZero();
            assertThat(
                            adminJdbc.queryForObject(
                                    "select count(*) from pg_roles where rolname=?",
                                    Long.class,
                                    role))
                    .isZero();
            Files.writeString(
                    evidenceDirectory().resolve("cleanup-" + schema + ".json"),
                    JSON.writeValueAsString(
                            Map.of(
                                    "schemaDropped",
                                    true,
                                    "roleDropped",
                                    true,
                                    "applicationClosed",
                                    !app.isActive(),
                                    "poolClosed",
                                    runtime.isClosed())));
            admin.close();
        }
    }

    static List<Map<String, Object>> assertPosting(
            OwnedRuntime context, ReceiptExpenseService.Expense event) {
        var rows = context.rows(event);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst())
                .containsEntry("tenant_id", event.tenantId().toString())
                .containsEntry("branch_id", event.branchId().toString())
                .containsEntry("source_type", "RECEIPT_PAYMENT")
                .containsEntry("source_id", event.receiptId().toString())
                .containsEntry("event_id", event.eventId().toString())
                .containsEntry("fund", event.fund())
                .containsEntry("direction", "OUT")
                .containsEntry("amount", event.amount().toPlainString())
                .containsEntry("shift_id", "NULL");
        assertThat(rows.getFirst().get("entry_id")).isNotNull();
        assertThat(rows.getFirst().get("created_at")).isNotEqualTo("NULL");
        return rows;
    }

    @Test
    void receiptFreshPostingCapturesRuntimeAndCommitBeforeSuccess() throws Exception {
        var event = expense("CASH", "100");
        var probe = arm(Mode.HOLD_COMMIT);
        HttpResponse<String> response;
        try (var worker = Executors.newSingleThreadExecutor()) {
            var pending = worker.submit(() -> owned.post(event));
            try {
                await(probe.atCommit);
                assertThat(pending.isDone()).as("HTTP pending until real commit").isFalse();
                assertThat(owned.rows(event)).isEmpty();
                var facts = probe.leader.get();
                assertThat(facts.steps)
                        .extracting(s -> s.get("step"))
                        .containsExactly("role", "tenant", "branch", "lock", "read", "write");
                assertThat(facts.steps.get(3).get("lockKey"))
                        .isEqualTo(event.tenantId() + ":" + event.receiptId());
                assertThat(facts.steps.getLast())
                        .containsEntry("affected", 1)
                        .containsEntry("tenant", event.tenantId().toString())
                        .containsEntry("branch", event.branchId().toString());
                for (var step : facts.steps) {
                    assertThat(step)
                            .containsEntry("rolsuper", false)
                            .containsEntry("rolbypassrls", false)
                            .containsEntry("user", owned.role)
                            .containsEntry("autoCommit", false);
                }
                assertThat(
                                owned.adminJdbc.queryForObject(
                                        "select tableowner<>? from pg_tables where schemaname=? and"
                                                + " tablename='cashbook_entries'",
                                        Boolean.class,
                                        owned.role,
                                        owned.schema))
                        .isTrue();
                assertThat(
                                owned.adminJdbc.queryForObject(
                                        "select relrowsecurity and relforcerowsecurity from"
                                                + " pg_class where oid=?::regclass",
                                        Boolean.class,
                                        owned.schema + ".cashbook_entries"))
                        .isTrue();
            } finally {
                probe.release.countDown();
            }
            response = pending.get(25, TimeUnit.SECONDS);
        }
        status(response, 200, "Success");
        probe.assertClean();
        assertThat(probe.leader.get().completion)
                .isEqualTo(TransactionSynchronization.STATUS_COMMITTED);
        record(
                "fresh-commit-ack",
                owned,
                probe,
                Map.of(
                        "http",
                        stable(response),
                        "observerBeforeCommit",
                        0,
                        "observerAfterCommit",
                        1,
                        "responsePendingAtBarrier",
                        true,
                        "rows",
                        assertPosting(owned, event)));
    }

    @Test
    void receiptSameEventReplayKeepsAllOriginalFields() throws Exception {
        var event = expense("CASH", "100");
        var probe = arm(Mode.NONE);
        status(owned.post(event), 200, "Success");
        var original = assertPosting(owned, event);
        var replay = owned.post(event);
        status(replay, 200, "Success");
        assertThat(owned.rows(event)).isEqualTo(original);
        probe.assertClean();
        record(
                "same-event",
                owned,
                probe,
                Map.of("http", stable(replay), "original", original, "after", owned.rows(event)));
    }

    @Test
    void receiptNewEventReplayKeepsTheFirstEventId() throws Exception {
        var event = expense("BANK", "100");
        var probe = arm(Mode.NONE);
        status(owned.post(event), 200, "Success");
        var original = assertPosting(owned, event);
        var alias =
                copy(
                        event,
                        id(),
                        event.tenantId(),
                        event.branchId(),
                        event.receiptId(),
                        "BANK",
                        "100");
        var reply = owned.post(alias);
        status(reply, 200, "Success");
        assertThat(owned.rows(event)).isEqualTo(original);
        probe.assertClean();
        assertThat(
                        owned.adminJdbc.queryForObject(
                                "select count(*) from "
                                        + owned.schema
                                        + ".cashflow_inbox where tenant_id=?",
                                Long.class,
                                event.tenantId()))
                .isZero();
        record(
                "new-event-alias",
                owned,
                probe,
                Map.of(
                        "http",
                        stable(reply),
                        "original",
                        original,
                        "after",
                        owned.rows(event),
                        "aliasEventPersisted",
                        false));
    }

    static void explicitConflict(String name, String fund, String amount) throws Exception {
        var event = expense("CASH", "100");
        var probe = arm(Mode.NONE);
        status(owned.post(event), 200, "Success");
        var original = assertPosting(owned, event);
        var conflict =
                copy(
                        event,
                        id(),
                        event.tenantId(),
                        event.branchId(),
                        event.receiptId(),
                        fund,
                        amount);
        var reply = owned.post(conflict);
        status(reply, 409, CONFLICT);
        String exceptionType = "";
        try {
            service.receive(conflict);
        } catch (RuntimeException failure) {
            exceptionType = failure.getClass().getName();
            assertThat(failure.getMessage()).contains(CONFLICT);
        }
        assertThat(exceptionType)
                .isIn(ResponseStatusException.class.getName(), ConflictException.class.getName());
        assertThat(owned.rows(event)).isEqualTo(original);
        probe.assertClean();
        assertThat(probe.transactions.values())
                .anyMatch(t -> t.completion == TransactionSynchronization.STATUS_ROLLED_BACK);
        record(
                name,
                owned,
                probe,
                Map.of(
                        "http",
                        stable(reply),
                        "exceptionType",
                        exceptionType,
                        "original",
                        original,
                        "after",
                        owned.rows(event)));
    }

    @Test
    void receiptFundOnlyConflictPreservesOriginal() throws Exception {
        explicitConflict("fund-conflict", "BANK", "100");
    }

    @Test
    void receiptAmountOnlyConflictPreservesOriginal() throws Exception {
        explicitConflict("amount-conflict", "CASH", "101");
    }

    @Test
    void receiptBranchConflictObservesNativeRlsAndUniqueFailure() throws Exception {
        var event = expense("CASH", "100");
        status(owned.post(event), 200, "Success");
        var original = assertPosting(owned, event);
        var other = copy(event, id(), event.tenantId(), id(), event.receiptId(), "CASH", "100");
        long visibleA =
                tx.execute(
                        s -> {
                            scope(jdbc, event);
                            return jdbc.queryForObject(
                                    "select count(*) from cashbook_entries where source_id=?",
                                    Long.class,
                                    event.receiptId());
                        });
        long visibleB =
                tx.execute(
                        s -> {
                            scope(jdbc, other);
                            return jdbc.queryForObject(
                                    "select count(*) from cashbook_entries where source_id=?",
                                    Long.class,
                                    event.receiptId());
                        });
        assertThat(visibleA).isEqualTo(1);
        assertThat(visibleB).isZero();
        var probe = arm(Mode.NONE);
        var response = owned.post(other);
        status(response, 409, INTEGRITY);
        assertThat(probe.failures)
                .anySatisfy(
                        f -> {
                            assertThat(f).containsEntry("sqlState", "23505");
                            assertThat(f.get("constraint").toString())
                                    .contains("tenant_id_source_type_source_id");
                            assertThat(f.get("springException").toString())
                                    .contains("DuplicateKeyException");
                        });
        assertThat(probe.leader.get().steps)
                .anySatisfy(
                        s -> assertThat(s).containsEntry("step", "read").containsEntry("rows", 0));
        assertThat(probe.leader.get().completion)
                .isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(owned.rows(event)).isEqualTo(original);
        probe.assertClean();
        record(
                "branch-hidden-unique",
                owned,
                probe,
                Map.of(
                        "http",
                        stable(response),
                        "visibleOriginalBranch",
                        visibleA,
                        "visibleOtherBranch",
                        visibleB,
                        "original",
                        original,
                        "after",
                        owned.rows(event)));
    }

    @Test
    void receiptDifferentTenantMayReuseReceiptAndEvent() throws Exception {
        var event = expense("CASH", "100");
        var probe = arm(Mode.NONE);
        status(owned.post(event), 200, "Success");
        var original = assertPosting(owned, event);
        var other =
                copy(
                        event,
                        event.eventId(),
                        id(),
                        event.branchId(),
                        event.receiptId(),
                        "BANK",
                        "200");
        var response = owned.post(other);
        status(response, 200, "Success");
        var second = assertPosting(owned, other);
        assertThat(owned.rows(event)).isEqualTo(original);
        probe.assertClean();
        record(
                "different-tenant",
                owned,
                probe,
                Map.of("http", stable(response), "original", original, "otherTenant", second));
    }

    @Test
    void receiptMissingOrInvalidBodyScopeNeverPosts() throws Exception {
        var event = expense("CASH", "100");
        String body = JSON.writeValueAsString(event);
        var probe = arm(Mode.NONE);
        var observed = new LinkedHashMap<String, Object>();
        for (String key : List.of("tenantId", "branchId", "receiptId", "eventId")) {
            Map<String, Object> missing = JSON.readValue(body, Map.class);
            missing.remove(key);
            var absent = owned.raw(JSON.writeValueAsString(missing), owned.secret, Map.of());
            status(absent, 400, "Validation failed");
            observed.put(key + "Missing", stable(absent));
            missing.put(key, "invalid-uuid");
            var invalid = owned.raw(JSON.writeValueAsString(missing), owned.secret, Map.of());
            status(invalid, 400, "Malformed JSON request body or invalid data format");
            observed.put(key + "Invalid", stable(invalid));
        }
        assertThat(probe.transactions).isEmpty();
        assertThat(owned.rows(event)).isEmpty();
        record("invalid-body-scope", owned, probe, observed);
    }

    @Test
    void receiptOptionalHeadersKeepBodyScopeAndServiceTrust() throws Exception {
        var event = expense("CASH", "100");
        var probe = arm(Mode.NONE);
        var response =
                owned.raw(
                        JSON.writeValueAsString(event),
                        owned.secret,
                        Map.of("X-Tenant-Id", id().toString(), "X-Branch-Id", id().toString()));
        status(response, 200, "Success");
        var original = assertPosting(owned, event);
        var invalid =
                owned.raw(
                        JSON.writeValueAsString(event),
                        owned.secret,
                        Map.of("X-Tenant-Id", "not-a-uuid"));
        assertThat(invalid.statusCode()).isEqualTo(400);
        var spoofed =
                owned.raw(
                        JSON.writeValueAsString(event),
                        owned.secret,
                        Map.of("X-User-Id", id().toString(), "X-User-Role", "OWNER"));
        assertThat(spoofed.statusCode()).isEqualTo(401);
        assertThat(owned.rows(event)).isEqualTo(original);
        probe.assertClean();
        record(
                "optional-headers",
                owned,
                probe,
                Map.of(
                        "validConflictingHeaders",
                        stable(response),
                        "malformedHeader",
                        stable(invalid),
                        "spoofedActor",
                        stable(spoofed),
                        "rows",
                        original));
    }

    static Map<String, Object> nativeWait(Probe probe, String kind) throws Exception {
        await(probe.waiterAtLock);
        var leader = probe.leader.get();
        long leaderPid = ((Number) leader.steps.getFirst().get("pid")).longValue();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        Map<String, Object> observation = null;
        while (System.nanoTime() < deadline) {
            for (var facts : probe.transactions.values()) {
                if (facts == leader || facts.steps.isEmpty()) {
                    continue;
                }
                long waiterPid = ((Number) facts.steps.getFirst().get("pid")).longValue();
                Boolean waiting =
                        adminJdbc.queryForObject(
                                "select exists(select 1 from pg_locks where pid=? and locktype=?"
                                        + " and not granted)",
                                Boolean.class,
                                waiterPid,
                                kind);
                if (Boolean.TRUE.equals(waiting)) {
                    String blockers =
                            adminJdbc.queryForObject(
                                    "select pg_blocking_pids(?::int)::text",
                                    String.class,
                                    waiterPid);
                    assertThat(waiterPid).isNotEqualTo(leaderPid);
                    assertThat(blockers).contains(Long.toString(leaderPid));
                    observation =
                            Map.of(
                                    "nativeLockType",
                                    kind,
                                    "leaderPid",
                                    leaderPid,
                                    "waiterPid",
                                    waiterPid,
                                    "blockedByLeader",
                                    true);
                    break;
                }
            }
            if (observation != null) {
                break;
            }
            Thread.sleep(10); // Poll native lock state; ordering is established by commit barriers.
        }
        assertThat(observation).as("native PostgreSQL wait,not sleep-only scheduling").isNotNull();
        return observation;
    }

    static void concurrent(
            String name,
            ReceiptExpenseService.Expense first,
            ReceiptExpenseService.Expense second,
            int secondStatus,
            String lockType)
            throws Exception {
        var probe = arm(Mode.HOLD_COMMIT);
        HttpResponse<String> winner, loser;
        Map<String, Object> wait;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> owned.post(first));
            await(probe.atCommit);
            var b = pool.submit(() -> owned.post(second));
            try {
                wait = nativeWait(probe, lockType);
                assertThat(a.isDone()).isFalse();
                assertThat(b.isDone()).isFalse();
                assertThat(owned.rows(first)).isEmpty();
            } finally {
                probe.release.countDown();
            }
            winner = a.get(25, TimeUnit.SECONDS);
            loser = b.get(25, TimeUnit.SECONDS);
        }
        status(winner, 200, "Success");
        status(
                loser,
                secondStatus,
                secondStatus == 200
                        ? "Success"
                        : first.branchId().equals(second.branchId())
                                        && first.receiptId().equals(second.receiptId())
                                ? CONFLICT
                                : INTEGRITY);
        var rows = assertPosting(owned, first);
        if (first.receiptId().equals(second.receiptId())) {
            assertThat(owned.rows(second)).isEqualTo(rows);
        } else {
            assertThat(owned.rows(second)).isEmpty();
        }
        probe.assertClean();
        assertThat(probe.transactions).hasSize(2);
        record(
                name,
                owned,
                probe,
                Map.of(
                        "winnerHttp",
                        stable(winner),
                        "secondHttp",
                        stable(loser),
                        "nativeWait",
                        wait,
                        "winnerRows",
                        rows,
                        "secondRows",
                        owned.rows(second)));
    }

    @Test
    void receiptConcurrentIdenticalDeliveryHasOnePosting() throws Exception {
        var event = expense("CASH", "100");
        concurrent("concurrent-identical", event, event, 200, "advisory");
    }

    @Test
    void receiptConcurrentAliasesKeepTheWinningEvent() throws Exception {
        for (boolean reverse : List.of(false, true)) {
            var a = expense("CASH", "100");
            var b = copy(a, id(), a.tenantId(), a.branchId(), a.receiptId(), "CASH", "100");
            concurrent(
                    "concurrent-alias-" + reverse,
                    reverse ? b : a,
                    reverse ? a : b,
                    200,
                    "advisory");
        }
    }

    @Test
    void receiptConcurrentConflictingContentHasOneWinner() throws Exception {
        int schedule = 0;
        for (var change :
                List.of(List.of("BANK", "100"), List.of("CASH", "101"), List.of("BANK", "101"))) {
            for (boolean reverse : List.of(false, true)) {
                var a = expense("CASH", "100");
                var b =
                        copy(
                                a,
                                id(),
                                a.tenantId(),
                                a.branchId(),
                                a.receiptId(),
                                change.get(0),
                                change.get(1));
                concurrent(
                        "concurrent-conflict-" + schedule++,
                        reverse ? b : a,
                        reverse ? a : b,
                        409,
                        "advisory");
            }
        }
    }

    @Test
    void receiptConcurrentCrossBranchHasGenericConflict() throws Exception {
        for (boolean reverse : List.of(false, true)) {
            var a = expense("CASH", "100");
            var b = copy(a, id(), a.tenantId(), id(), a.receiptId(), "CASH", "100");
            concurrent(
                    "concurrent-branch-" + reverse,
                    reverse ? b : a,
                    reverse ? a : b,
                    409,
                    "advisory");
        }
    }

    @Test
    void receiptConcurrentEventCollisionWaitsOnDatabaseTransaction() throws Exception {
        var a = expense("CASH", "100");
        var b = copy(a, a.eventId(), a.tenantId(), a.branchId(), id(), "BANK", "200");
        concurrent("concurrent-event-collision", a, b, 409, "transactionid");
    }

    @Test
    void receiptNativeReadFailureRollsBackBeforeInsert() throws Exception {
        var event = expense("CASH", "100");
        var probe = arm(Mode.NONE);
        HttpResponse<String> failed;
        adminJdbc.execute("REVOKE SELECT ON " + schema + ".cashbook_entries FROM " + role);
        try {
            failed = owned.post(event);
        } finally {
            adminJdbc.execute("GRANT SELECT ON " + schema + ".cashbook_entries TO " + role);
        }
        status(failed, 500, "An unexpected error occurred. Please try again later.");
        assertThat(probe.failures)
                .anySatisfy(
                        f ->
                                assertThat(f)
                                        .containsEntry("step", "read")
                                        .containsEntry("sqlState", "42501"));
        assertThat(owned.rows(event)).isEmpty();
        probe.assertClean();
        armed = null;
        status(owned.post(event), 200, "Success");
        record(
                "native-preinsert-failure",
                owned,
                probe,
                Map.of(
                        "http",
                        stable(failed),
                        "rowsAfterFailure",
                        0,
                        "retryRows",
                        assertPosting(owned, event),
                        "originalGrantsRestored",
                        true));
    }

    @Test
    void receiptNativeInsertFaultNeverAcknowledges() throws Exception {
        var event = expense("CASH", "100");
        var probe = arm(Mode.NONE);
        adminJdbc.execute(
                "CREATE FUNCTION "
                        + schema
                        + ".qa_receipt_insert_failure() RETURNS trigger LANGUAGE plpgsql AS $$"
                        + " BEGIN RAISE EXCEPTION USING ERRCODE='23514',MESSAGE='Owned QA insert"
                        + " fault',CONSTRAINT='qa_receipt_insert_fault'; END; $$");
        adminJdbc.execute(
                "CREATE TRIGGER qa_receipt_insert_fault BEFORE INSERT ON "
                        + schema
                        + ".cashbook_entries FOR EACH ROW EXECUTE FUNCTION "
                        + schema
                        + ".qa_receipt_insert_failure()");
        HttpResponse<String> failed;
        try {
            failed = owned.post(event);
        } finally {
            adminJdbc.execute(
                    "DROP TRIGGER qa_receipt_insert_fault ON " + schema + ".cashbook_entries");
            adminJdbc.execute("DROP FUNCTION " + schema + ".qa_receipt_insert_failure()");
        }
        status(failed, 409, INTEGRITY);
        assertThat(probe.failures)
                .anySatisfy(
                        f ->
                                assertThat(f)
                                        .containsEntry("step", "write")
                                        .containsEntry("sqlState", "23514")
                                        .containsEntry("constraint", "qa_receipt_insert_fault"));
        assertThat(owned.rows(event)).isEmpty();
        probe.assertClean();
        armed = null;
        status(owned.post(event), 200, "Success");
        record(
                "native-insert-failure",
                owned,
                probe,
                Map.of(
                        "http",
                        stable(failed),
                        "rowsAfterFailure",
                        0,
                        "retryRows",
                        assertPosting(owned, event),
                        "testOwnedTriggerRemoved",
                        true));
    }

    static void rollbackFault(String name, Mode fault, String reason) throws Exception {
        var event = expense("BANK", "100");
        var probe = arm(fault);
        var response = owned.post(event);
        status(response, 400, reason);
        probe.assertClean();
        assertThat(probe.leader.get().completion)
                .isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(probe.leader.get().steps.getLast())
                .containsEntry("step", "write")
                .containsEntry("affected", 1);
        assertThat(owned.rows(event)).isEmpty();
        armed = null;
        status(owned.post(event), 200, "Success");
        status(owned.post(event), 200, "Success");
        record(
                name,
                owned,
                probe,
                Map.of(
                        "http",
                        stable(response),
                        "rowsAfterFailure",
                        0,
                        "retryRows",
                        assertPosting(owned, event),
                        "noSuccessfulAckForRolledBackTransaction",
                        true));
    }

    @Test
    void receiptAfterWriteFaultRollsBackAndAllowsRetry() throws Exception {
        rollbackFault(
                "after-write-rollback", Mode.AFTER_WRITE, "AR22 receipt owned after-write fault");
    }

    @Test
    void receiptBeforeCommitFailureNeverAcknowledges() throws Exception {
        rollbackFault(
                "precommit-rollback", Mode.BEFORE_COMMIT, "AR22 receipt owned precommit fault");
    }

    @Test
    void receiptBypassRuntimeIsRejectedBeforeScopeOrWrite() throws Exception {
        try (var unsafe = new OwnedRuntime(1, true)) {
            var event = expense("CASH", "100");
            var probe = arm(Mode.NONE);
            var response = unsafe.post(event);
            status(response, 400, "Cashflow runtime cannot bypass RLS");
            probe.assertClean();
            assertThat(probe.leader.get().steps)
                    .extracting(s -> s.get("step"))
                    .containsExactly("role");
            assertThat(probe.leader.get().steps.getFirst()).containsEntry("rolsuper", true);
            assertThat(unsafe.rows(event)).isEmpty();
            record(
                    "unsafe-role-denied",
                    unsafe,
                    probe,
                    Map.of("http", stable(response), "rows", 0));
            armed = null;
        }
    }

    @Test
    void receiptSingleConnectionPoolCleansScopeAfterCommitAndRollback() throws Exception {
        try (var single = new OwnedRuntime(1, false)) {
            var a = expense("CASH", "100");
            var probe = arm(Mode.NONE);
            status(single.post(a), 200, "Success");
            probe.assertClean();
            int pid = single.jdbc.queryForObject("select pg_backend_pid()", Integer.class);
            assertThat(
                            single.jdbc.queryForObject(
                                    "select nullif(current_setting('app.tenant_id',true),'') is"
                                            + " null and"
                                            + " nullif(current_setting('app.branch_id',true),'') is"
                                            + " null",
                                    Boolean.class))
                    .isTrue();
            record(
                    "single-pool-commit",
                    single,
                    probe,
                    Map.of(
                            "rows",
                            assertPosting(single, a),
                            "samePhysicalPid",
                            pid,
                            "scopeCleared",
                            true));
            var b = expense("BANK", "200");
            var failed = arm(Mode.BEFORE_COMMIT);
            var response = single.post(b);
            status(response, 400, "AR22 receipt owned precommit fault");
            failed.assertClean();
            assertThat(single.rows(b)).isEmpty();
            armed = null;
            assertThat(single.jdbc.queryForObject("select pg_backend_pid()", Integer.class))
                    .isEqualTo(pid);
            assertThat(
                            single.jdbc.queryForObject(
                                    "select nullif(current_setting('app.tenant_id',true),'') is"
                                            + " null and"
                                            + " nullif(current_setting('app.branch_id',true),'') is"
                                            + " null",
                                    Boolean.class))
                    .isTrue();
            var later = arm(Mode.NONE);
            status(single.post(b), 200, "Success");
            later.assertClean();
            assertThat(single.jdbc.queryForObject("select pg_backend_pid()", Integer.class))
                    .isEqualTo(pid);
            assertThat(single.rows(a)).hasSize(1);
            record(
                    "single-pool-rollback-reuse",
                    single,
                    failed,
                    Map.of(
                            "http",
                            stable(response),
                            "samePhysicalPid",
                            pid,
                            "scopeCleared",
                            true,
                            "retryRows",
                            assertPosting(single, b)));
            armed = null;
        }
    }

    @Test
    void receiptEventKeyCollisionCannotCreateAnotherReceiptOrSource() throws Exception {
        var a = expense("CASH", "100");
        status(owned.post(a), 200, "Success");
        var original = assertPosting(owned, a);
        var b = copy(a, a.eventId(), a.tenantId(), a.branchId(), id(), "BANK", "200");
        var probe = arm(Mode.NONE);
        var response = owned.post(b);
        status(response, 409, INTEGRITY);
        assertThat(probe.failures)
                .anySatisfy(
                        f -> {
                            assertThat(f).containsEntry("sqlState", "23505");
                            assertThat(f.get("constraint").toString())
                                    .contains("tenant_id_event_id");
                        });
        assertThat(owned.rows(a)).isEqualTo(original);
        assertThat(owned.rows(b)).isEmpty();
        UUID orderEvent = id();
        adminJdbc.update(
                "insert into "
                        + schema
                        + ".cashbook_entries(tenant_id,branch_id,source_type,source_id,event_id,fund,direction,amount)"
                        + " values (?,?,'ORDER_PAYMENT',?,?,'BANK','IN',50)",
                a.tenantId(),
                a.branchId(),
                id(),
                orderEvent);
        var c = copy(a, orderEvent, a.tenantId(), a.branchId(), id(), "CASH", "50");
        var orderCollision = owned.post(c);
        status(orderCollision, 409, INTEGRITY);
        assertThat(owned.rows(c)).isEmpty();
        probe.assertClean();
        record(
                "event-key-collision",
                owned,
                probe,
                Map.of(
                        "http",
                        stable(response),
                        "orderCollisionHttp",
                        stable(orderCollision),
                        "original",
                        original,
                        "after",
                        owned.rows(a),
                        "newReceiptRows",
                        0,
                        "OrderRowIsFixtureSeed",
                        true));
    }

    @Test
    void receiptAliasEdgesDoNotInventEventOwnership() throws Exception {
        var a = expense("CASH", "100");
        var b = copy(a, id(), a.tenantId(), a.branchId(), id(), "BANK", "200");
        var probe = arm(Mode.NONE);
        status(owned.post(a), 200, "Success");
        status(owned.post(b), 200, "Success");
        var originalA = assertPosting(owned, a);
        var originalB = assertPosting(owned, b);
        var reserved =
                copy(a, b.eventId(), a.tenantId(), a.branchId(), a.receiptId(), "CASH", "100");
        var reservedReply = owned.post(reserved);
        status(reservedReply, 200, "Success");
        UUID unrecordedEvent = id();
        var alias =
                copy(a, unrecordedEvent, a.tenantId(), a.branchId(), a.receiptId(), "CASH", "100");
        status(owned.post(alias), 200, "Success");
        var c = copy(a, unrecordedEvent, a.tenantId(), a.branchId(), id(), "BANK", "300");
        var newReceipt = owned.post(c);
        status(newReceipt, 200, "Success");
        assertThat(owned.rows(a)).isEqualTo(originalA);
        assertThat(owned.rows(b)).isEqualTo(originalB);
        var rowC = assertPosting(owned, c);
        probe.assertClean();
        record(
                "alias-policy-edges",
                owned,
                probe,
                Map.of(
                        "reservedAliasHttp",
                        stable(reservedReply),
                        "unrecordedAliasNewReceiptHttp",
                        stable(newReceipt),
                        "originalA",
                        originalA,
                        "originalB",
                        originalB,
                        "newReceipt",
                        rowC,
                        "classification",
                        "EXISTING_POLICY_EDGE_CONFIRMED",
                        "strongerAliasOwnershipGuaranteed",
                        false));
    }

    @Test
    void receiptImmutableTriggerRejectsFinancialHistoryChanges() throws Exception {
        var event = expense("CASH", "100");
        status(owned.post(event), 200, "Success");
        var original = assertPosting(owned, event);
        var errors = new ArrayList<String>();
        for (String sql :
                List.of(
                        "update "
                                + schema
                                + ".cashbook_entries set amount=amount+1 where source_id=?",
                        "delete from " + schema + ".cashbook_entries where source_id=?")) {
            try (var connection = admin.getConnection();
                    var statement = connection.prepareStatement(sql)) {
                statement.setObject(1, event.receiptId());
                statement.executeUpdate();
                fail("Immutable history trigger must reject the owned diagnostic mutation");
            } catch (SQLException failure) {
                assertThat(failure.getSQLState()).isEqualTo("P0001");
                assertThat(failure.getMessage()).contains("Cashbook is immutable");
                errors.add(failure.getSQLState());
            }
        }
        assertThat(owned.rows(event)).isEqualTo(original);
        record(
                "immutable-trigger",
                owned,
                null,
                Map.of("sqlStates", errors, "original", original, "after", owned.rows(event)));
    }

    @Test
    void receiptLostAckRetryKeepsOneCommittedPosting() throws Exception {
        var event = expense("CASH", "100");
        var probe = arm(Mode.NONE);
        var forwarded = new CountDownLatch(1);
        var downstream = new AtomicReference<HttpResponse<String>>();
        var forwardingFailure = new AtomicReference<Throwable>();
        var calls = new AtomicInteger();
        var proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy.createContext(
                "/internal/receipt-expenses",
                exchange -> {
                    try {
                        calls.incrementAndGet();
                        exchange.getRequestBody().readAllBytes();
                        downstream.set(owned.post(event));
                    } catch (Throwable failure) {
                        forwardingFailure.set(failure);
                    } finally {
                        exchange.close();
                        forwarded.countDown();
                    } // Drop ACK,not the Cashflow transaction.
                });
        proxy.start();
        byte[] lost;
        try (var socket = new Socket("127.0.0.1", proxy.getAddress().getPort())) {
            socket.setSoTimeout(10000);
            byte[] body = JSON.writeValueAsBytes(event);
            String headers =
                    "POST /internal/receipt-expenses HTTP/1.1\r\n"
                            + "Host: 127.0.0.1\r\n"
                            + "Content-Type: application/json\r\n"
                            + "Connection: close\r\n"
                            + "Content-Length: "
                            + body.length
                            + "\r\n\r\n";
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(body);
            socket.getOutputStream().flush();
            lost = socket.getInputStream().readAllBytes();
            await(forwarded);
        } finally {
            proxy.stop(0);
        }
        assertThat(forwardingFailure.get()).isNull();
        assertThat(calls.get()).isEqualTo(1);
        status(downstream.get(), 200, "Success");
        assertThat(lost).isEmpty();
        var committed = assertPosting(owned, event);
        var retried = owned.post(event);
        status(retried, 200, "Success");
        assertThat(owned.rows(event)).isEqualTo(committed);
        probe.assertClean();
        record(
                "lost-ack-retry",
                owned,
                probe,
                Map.of(
                        "downstreamHttp",
                        stable(downstream.get()),
                        "retryHttp",
                        stable(retried),
                        "upstreamResponseBytes",
                        lost.length,
                        "original",
                        committed,
                        "after",
                        owned.rows(event),
                        "mechanism",
                        "owned loopback forwarding proxy drops response after actual Cashflow"
                                + " commit"));
    }

    @Test
    void receiptActualHttpValidationAndCredentialBodiesAreCharacterized() throws Exception {
        var event = expense("CASH", "100");
        String input = JSON.writeValueAsString(event);
        var probe = arm(Mode.NONE);
        var results = new LinkedHashMap<String, Object>();
        var missing = owned.raw(input, null, Map.of());
        assertThat(missing.statusCode()).isEqualTo(401);
        results.put("missingCredential", stable(missing));
        var wrong = owned.raw(input, "incorrect-owned-qa-credential", Map.of());
        assertThat(wrong.statusCode()).isEqualTo(401);
        results.put("wrongCredential", stable(wrong));
        var malformed = owned.raw("{", owned.secret, Map.of());
        status(malformed, 400, "Malformed JSON request body or invalid data format");
        results.put("malformedJson", stable(malformed));
        var badAndUnauthorized = owned.raw("{", null, Map.of());
        assertThat(badAndUnauthorized.statusCode()).isEqualTo(400);
        results.put("validationBeforeCredential", stable(badAndUnauthorized));
        for (var change :
                List.of(
                        Map.<String, Object>of("schemaVersion", 2),
                        Map.<String, Object>of("schemaVersion", 0),
                        Map.<String, Object>of("fund", "CARD"),
                        Map.<String, Object>of("amount", 0),
                        Map.<String, Object>of("amount", -1),
                        Map.<String, Object>of("amount", new BigDecimal("1.5")),
                        Map.<String, Object>of("amount", new BigDecimal("100000000000000")))) {
            Map<String, Object> body = JSON.readValue(input, Map.class);
            body.putAll(change);
            var response = owned.raw(JSON.writeValueAsString(body), owned.secret, Map.of());
            status(response, 400, "Validation failed");
            results.put(change.toString(), stable(response));
        }
        Map<String, Object> absentVersion = JSON.readValue(input, Map.class);
        absentVersion.remove("schemaVersion");
        var absent = owned.raw(JSON.writeValueAsString(absentVersion), owned.secret, Map.of());
        assertThat(absent.statusCode()).isEqualTo(400);
        results.put("missingSchemaVersion", stable(absent));
        Map<String, Object> unknown = JSON.readValue(input, Map.class);
        unknown.put("extra", "not-in-contract");
        var extra = owned.raw(JSON.writeValueAsString(unknown), owned.secret, Map.of());
        assertThat(extra.statusCode()).isEqualTo(400);
        results.put("unknownProperty", stable(extra));
        assertThat(probe.transactions).isEmpty();
        assertThat(owned.rows(event)).isEmpty();
        // Direct-service validation is an existing limited boundary,not a stronger new policy.
        var direct =
                new ReceiptExpenseService.Expense(
                        2, id(), id(), id(), id(), "BANK", new BigDecimal("10"));
        armed = null;
        service.receive(direct);
        assertPosting(owned, direct);
        results.put("directServiceUnsupportedVersionAccepted", true);
        record("actual-http-validation", owned, probe, results);
    }
}
