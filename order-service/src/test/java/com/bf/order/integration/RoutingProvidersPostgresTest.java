package com.bf.order.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.order.domain.TakeawayPolicy;
import com.sun.net.httpserver.HttpServer;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * Three actual provider binaries, production migrations and non-owner runtime roles. Only unrelated
 * Table/Cashflow/Recipe prerequisites use explicitly named QA doubles. No mock Catalog quote,
 * Kitchen route, Kitchen receipt or Order persistence.
 */
@EnabledIfEnvironmentVariable(
        named = "KITCHEN_TEST_JDBC_URL",
        matches = ".*[/]kitchen_routing_test")
class RoutingProvidersPostgresTest {
    static final Path REPO = Path.of("..").toAbsolutePath().normalize();
    static final JsonMapper JSON = JsonMapper.builder().findAndAddModules().build();
    static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    static final UUID TENANT = UUID.randomUUID(),
            BRANCH = UUID.randomUUID(),
            ACTOR = UUID.randomUUID();
    static final UUID SHIFT = UUID.randomUUID();
    static final String GATEWAY = token(),
            CREDENTIAL = token(),
            KREDENTIAL = token(),
            LEGACY = token(),
            RREDENTIAL = token();
    static final List<Provider> OWNED = new ArrayList<>();
    static Provider catalog, kitchen, kitchenReplica, order;
    static HttpServer prerequisites, forwarding;
    static Path runDirectory;
    static final AtomicReference<String> deliveryMode = new AtomicReference<>("PASS");
    static volatile CountDownLatch forwarded = new CountDownLatch(1),
            release = new CountDownLatch(1);
    UUID product, category, variant, productArea, categoryArea, defaultArea;

    static String token() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String digest(String value) throws Exception {
        return HexFormat.of()
                .formatHex(
                        MessageDigest.getInstance("SHA-256")
                                .digest(value.getBytes(StandardCharsets.US_ASCII)));
    }

    static final class Provider {
        final String module, schema, role, password, url;
        final JdbcTemplate root;
        final Map<String, String> extra = new HashMap<>();
        final Path registry;
        ServerSocket portReservation;
        final int port;
        Process process;
        boolean ownsDatabase = true;

        Provider(Provider shared) throws Exception {
            module = shared.module;
            schema = shared.schema;
            role = shared.role;
            password = shared.password;
            url = shared.url;
            root = shared.root;
            registry = shared.registry;
            ownsDatabase = false;
            portReservation = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            port = portReservation.getLocalPort();
            OWNED.add(this);
        }

        Provider(String module, String prefix) throws Exception {
            this.module = module;
            url = System.getenv(prefix + "_TEST_JDBC_URL");
            if (url == null
                    || !url.matches(
                            "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/"
                                + "(order_us19_test|catalog_evidence_test|kitchen_routing_test|recipe_reference_test)")) {
                throw new IllegalStateException("Owned loopback database required");
            }
            root =
                    new JdbcTemplate(
                            new DriverManagerDataSource(
                                    url,
                                    System.getenv(prefix + "_TEST_DB_USER"),
                                    System.getenv(prefix + "_TEST_DB_PASSWORD")));
            schema = "route_" + UUID.randomUUID().toString().replace("-", "");
            role = schema;
            password = token();
            registry = runDirectory.resolve(module + "-grants.json");
            portReservation = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            port = portReservation.getLocalPort();
            OWNED.add(this);
            root.execute("create schema " + schema);
            root.execute(
                    "create role "
                            + role
                            + " login nosuperuser nobypassrls nocreatedb nocreaterole noinherit"
                            + " password '"
                            + password
                            + "'");
            Flyway.configure()
                    .dataSource(root.getDataSource())
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations(
                            "filesystem:"
                                    + REPO.resolve(module + "/src/main/resources/db/migration")
                                            .toString()
                                            .replace('\\', '/'))
                    .load()
                    .migrate();
            root.execute("grant usage on schema " + schema + " to " + role);
            if (module.equals("catalog-service")) {
                root.execute("grant execute on function " + schema + ".catalog_owner_graph_valid(uuid), "
                        + schema + ".catalog_due_tenants(), " + schema + ".catalog_quote_setting(uuid,uuid,uuid) to " + role);
            }
            root.execute("grant select on all tables in schema " + schema + " to " + role);
            if (module.equals("kitchen-service")) {
                root.execute("grant update on " + schema + ".prep_areas to " + role);
                root.execute("grant insert on " + schema + ".kitchen_status_history to " + role);
                root.execute(
                        "grant insert,update on "
                                + schema
                                + ".kitchen_tickets,"
                                + schema
                                + ".kitchen_ticket_items,"
                                + schema
                                + ".kitchen_inbox to "
                                + role);
            }
            if (module.equals("order-service")) {
                for (String name :
                        List.of(
                                "orders",
                                "order_table_epochs",
                                "table_reservations",
                                "order_outbox",
                                "order_queue_counters")) {
                    root.execute("grant insert,update on " + schema + "." + name + " to " + role);
                }
                for (String name :
                        List.of(
                                "order_items",
                                "order_contacts",
                                "order_discounts",
                                "order_line_discounts",
                                "order_service_fees",
                                "order_payments")) {
                    root.execute(
                            "grant insert,update,delete on " + schema + "." + name + " to " + role);
                }
                for (String name :
                        List.of(
                                "order_send_batches",
                                "order_send_parts",
                                "order_operations",
                                "order_contact_audit")) {
                    root.execute("grant insert on " + schema + "." + name + " to " + role);
                }
            }
        }

        String base() {
            return "http://127.0.0.1:" + port;
        }

        String expectedOpenApiTitle() {
            return switch (module) {
                case "catalog-service" -> "Catalog Service API";
                case "kitchen-service" -> "Kitchen Service API";
                case "order-service" -> "BF Order US-08 / US-27 / per-payment Cashflow";
                case "recipe-service" -> "Recipe Service API";
                default -> throw new IllegalStateException("Unknown provider module: " + module);
            };
        }

        void start() throws Exception {
            if (process == null) {
                assertThat(portReservation.isClosed()).isFalse();
            }
            Path jar;
            try (var files = Files.list(REPO.resolve(module + "/build/libs"))) {
                jar =
                        files.filter(
                                        p ->
                                                p.toString().endsWith(".jar")
                                                        && !p.toString().contains("-plain")
                                                        && !p.toString().contains("-stubs"))
                                .findFirst()
                                .orElseThrow();
            }
            var builder =
                    new ProcessBuilder(
                            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                            "-Xmx256m",
                            "-jar",
                            jar.toString());
            var env = builder.environment();
            var inherited = new HashMap<>(env);
            env.clear();
            for (String name :
                    List.of(
                            "PATH",
                            "Path",
                            "SystemRoot",
                            "SYSTEMROOT",
                            "WINDIR",
                            "TEMP",
                            "TMP",
                            "USERPROFILE",
                            "HOME")) {
                if (inherited.containsKey(name)) {
                    env.put(name, inherited.get(name));
                }
            }
            env.putAll(
                    Map.of(
                            "BF_QA_RUN_ID",
                            System.getenv("BF_QA_RUN_ID"),
                            "SERVER_ADDRESS",
                            "127.0.0.1",
                            "SERVER_PORT",
                            "" + port,
                            "SPRING_DATASOURCE_URL",
                            url + "?currentSchema=" + schema,
                            "SPRING_DATASOURCE_USERNAME",
                            role,
                            "SPRING_DATASOURCE_PASSWORD",
                            password,
                            "SPRING_FLYWAY_ENABLED",
                            "false",
                            "SPRING_JPA_HIBERNATE_DDL_AUTO",
                            "none",
                            "SPRING_JPA_SHOW_SQL",
                            "false",
                            "SPRING_JPA_OPEN_IN_VIEW",
                            "false"));
            env.put("SPRING_CONFIG_LOCATION", "classpath:/application.yml");
            env.put("SECURITY_INTERNAL_SECRET_KEY", GATEWAY);
            env.put("INTERNAL_GATEWAY_SECRET", GATEWAY);
            env.put("BF_SERVICE_TRUST_GRANTS_FILE", registry.toString());
            env.put("BF_SERVICE_TRUST_ENVIRONMENT", "isolated-qa");
            env.put("BF_SERVICE_TRUST_ALLOW_LOOPBACK_HTTP", "true");
            env.put("CATALOG_ORDER_SECRET", LEGACY);
            env.put("KITCHEN_ORDER_SECRET", LEGACY);
            env.putAll(extra);
            builder.directory(runDirectory.toFile());
            builder.redirectErrorStream(true)
                    .redirectOutput(
                            ProcessBuilder.Redirect.appendTo(
                                    runDirectory.resolve(module + "-" + port + ".log").toFile()));
            if (!portReservation.isClosed()) {
                portReservation.close();
            }
            process = builder.start();
            await(
                    () -> {
                        if (!process.isAlive()) {
                            throw new AssertionError(module + " exited; inspect owned fixture log");
                        }
                        try {
                            var response =
                                    HTTP.send(
                                            HttpRequest.newBuilder(
                                                            URI.create(base() + "/v3/api-docs"))
                                                    .timeout(Duration.ofSeconds(2))
                                                    .GET()
                                                    .build(),
                                            HttpResponse.BodyHandlers.ofString());
                            if (response.statusCode() != 200) {
                                return false;
                            }
                            String title =
                                    JSON.readTree(response.body())
                                            .path("info")
                                            .path("title")
                                            .asText();
                            if (!expectedOpenApiTitle().equals(title)) {
                                throw new AssertionError(
                                        module + " identity mismatch during provider startup");
                            }
                            return true;
                        } catch (AssertionError failure) {
                            throw failure;
                        } catch (Exception ex) {
                            return false;
                        }
                    },
                    100,
                    module + " identity startup");
        }

        void stop() throws Exception {
            stop(false);
        }

        void stopForRestart() throws Exception {
            stop(true);
        }

        private void stop(boolean reservePortForRestart) throws Exception {
            terminateOwned(process);
            if (reservePortForRestart && portReservation.isClosed()) {
                portReservation = reserveAfterTermination(process, port, Duration.ofSeconds(3));
            } else if (!reservePortForRestart && !portReservation.isClosed()) {
                portReservation.close();
            }
        }

        static void terminateOwned(Process owned) throws InterruptedException {
            if (owned == null) {
                return;
            }
            if (owned.isAlive()) {
                owned.destroy();
                if (!owned.waitFor(12, TimeUnit.SECONDS)) {
                    owned.destroyForcibly();
                    if (!owned.waitFor(12, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "Owned provider did not terminate after forced shutdown");
                    }
                }
            }
            if (owned.isAlive()) {
                throw new IllegalStateException(
                        "Owned provider remains alive; refusing restart reservation");
            }
        }

        static ServerSocket reserveAfterTermination(
                Process owned, int port, Duration releaseTimeout)
                throws IOException, InterruptedException {
            if (owned == null || owned.isAlive()) {
                throw new IllegalStateException(
                        "Provider termination must be verified before reserving its port");
            }
            if (releaseTimeout.isNegative()
                    || releaseTimeout.isZero()
                    || releaseTimeout.compareTo(Duration.ofSeconds(3)) > 0) {
                throw new IllegalArgumentException(
                        "Port-release deadline must be positive and at most three seconds");
            }
            long deadline = System.nanoTime() + releaseTimeout.toNanos();
            int attempts = 0;
            while (true) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException(
                            "Interrupted while awaiting owned provider port release");
                }
                var reservation = new ServerSocket();
                try {
                    // Keep default exclusive binding. Never enable address reuse to take another
                    // listener's port.
                    reservation.bind(
                            new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1);
                    System.out.println(
                            "QA lifecycle: terminationVerified=true port="
                                    + port
                                    + " bindAttempts="
                                    + (++attempts));
                    return reservation;
                } catch (BindException unavailable) {
                    reservation.close();
                    attempts++;
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        throw unavailable;
                    }
                    // Poll bind readiness, not time alone; never retry the business scenario or
                    // kill a listener.
                    LockSupport.parkNanos(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(20)));
                } catch (IOException failure) {
                    reservation.close();
                    throw failure;
                }
            }
        }

        static void publishRegistrySnapshot(Path next, Path target)
                throws IOException, InterruptedException {
            if (!next.toAbsolutePath().getParent().equals(target.toAbsolutePath().getParent())
                    || !next.getFileName().toString().equals(target.getFileName() + ".next")) {
                throw new IllegalArgumentException(
                        "Fixture snapshot replacement must use its adjacent prepared .next file");
            }
            boolean windows = System.getProperty("os.name", "").startsWith("Windows");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            int attempts = 0;
            while (true) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException(
                            "Interrupted while publishing owned fixture snapshot");
                }
                try {
                    Files.move(
                            next,
                            target,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                    if (++attempts > 1) {
                        System.out.println("QA file lifecycle: atomicPublishAttempts=" + attempts);
                    }
                    return;
                } catch (AccessDeniedException denied) {
                    attempts++;
                    long remaining = deadline - System.nanoTime();
                    if (!windows || remaining <= 0) {
                        throw denied;
                    }
                    // Readiness is the atomic move itself; never regenerate grants or extend
                    // timestamps.
                    LockSupport.parkNanos(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(20)));
                }
            }
        }

        int count(String table, UUID event) {
            return root.queryForObject(
                    "select count(*) from " + schema + "." + table + " where event_id=?",
                    Integer.class,
                    event);
        }
    }

    static void await(BooleanSupplier condition, int seconds, String description) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out: " + description);
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(30));
        }
    }

    static Map<String, Object> grant(
            String credential,
            String provider,
            List<String> actions,
            boolean enabled,
            Instant from,
            Instant until)
            throws Exception {
        var grant = new HashMap<String, Object>();
        grant.put("credentialId", digest(credential).substring(0, 12));
        grant.put("serviceId", "order-service");
        grant.put("audience", provider);
        grant.put("environment", "isolated-qa");
        grant.put("verifier", digest(credential));
        grant.put("enabled", enabled);
        grant.put("notBefore", from.toString());
        grant.put("expiresAt", until.toString());
        grant.put("grantRevision", "qa-1");
        grant.put("actions", actions);
        grant.put("allowedScopes", List.of(Map.of("tenantId", TENANT, "branchId", BRANCH)));
        return grant;
    }

    static final List<String> KITCHEN_ACTIONS =
            List.of(
                    "KITCHEN_ROUTE_RESOLVE",
                    "KITCHEN_TICKET_RECEIVE_DINE_IN",
                    "KITCHEN_TICKET_RECEIVE_TAKEAWAY");

    static void registry(Provider provider, List<Map<String, Object>> grants, Instant validUntil)
            throws Exception {
        // Atomic replacement prevents reading partially refreshed verifier snapshots.
        Path next = provider.registry.resolveSibling(provider.registry.getFileName() + ".next");
        Files.writeString(
                next,
                JSON.writeValueAsString(
                        Map.of(
                                "schemaVersion",
                                1,
                                "validUntil",
                                validUntil.toString(),
                                "grants",
                                grants)));
        Provider.publishRegistrySnapshot(next, provider.registry);
    }

    static void refreshRegistry() throws Exception {
        Instant now = Instant.now();
        registry(
                catalog,
                List.of(
                        grant(
                                CREDENTIAL,
                                catalog.module,
                                List.of("CATALOG_SALES_QUOTE"),
                                true,
                                now.minusSeconds(60),
                                now.plusSeconds(7200))),
                now.plusSeconds(290));
        registry(
                kitchen,
                List.of(
                        grant(
                                KREDENTIAL,
                                kitchen.module,
                                KITCHEN_ACTIONS,
                                true,
                                now.minusSeconds(60),
                                now.plusSeconds(7200))),
                now.plusSeconds(290));
    }

    static void assertDistinctProviderPorts() {
        var ports = OWNED.stream().map(provider -> provider.port).toList();
        assertThat(ports).doesNotHaveDuplicates();
    }

    @BeforeAll
    static void start() throws Exception {
        assertThat(System.getenv("BF_QA_RUN_ID")).matches("[a-f0-9]{32}");
        runDirectory =
                Files.createDirectories(
                        REPO.resolve("build/qip-ar13/providers/" + System.getenv("BF_QA_RUN_ID")));
        catalog = new Provider("catalog-service", "CATALOG");
        kitchen = new Provider("kitchen-service", "KITCHEN");
        order = new Provider("order-service", "ORDER");
        assertDistinctProviderPorts();
        refreshRegistry();
        catalog.start();
        kitchen.extra.put("SPRING_PROFILES_ACTIVE", "local");
        kitchen.start();
        kitchenReplica = new Provider(kitchen);
        assertDistinctProviderPorts();
        kitchenReplica.start();
        prerequisites = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // QA doubles for unrelated prerequisites only; never used for routing proof.
        prerequisites.createContext(
                "/qa-prerequisite",
                exchange -> {
                    var body =
                            JSON.readTree(
                                    new String(
                                            exchange.getRequestBody().readAllBytes(),
                                            StandardCharsets.UTF_8));
                    Object data;
                    if (exchange.getRequestURI().getPath().endsWith("shift")) {
                        data =
                                Map.of(
                                        "shiftId",
                                        SHIFT,
                                        "tenantId",
                                        TENANT,
                                        "branchId",
                                        BRANCH,
                                        "status",
                                        "OPEN");
                    } else if (exchange.getRequestURI().getPath().endsWith("policy")) {
                        var now = Instant.now();
                        data = new TakeawayPolicy(TENANT, BRANCH, true, "Asia/Ho_Chi_Minh",
                                LocalTime.MIDNIGHT, 1, 999, "qa", now.minusSeconds(60),
                                now.plusSeconds(600), false, null);
                    } else if (exchange.getRequestURI().getPath().endsWith("table")) {
                        data =
                                Map.of(
                                        "tableName",
                                        "Bàn 07",
                                        "tableId",
                                        body.path("tableId").asText(),
                                        "tenantId",
                                        TENANT,
                                        "branchId",
                                        BRANCH,
                                        "active",
                                        true,
                                        "status",
                                        "AVAILABLE");
                    } else if (exchange.getRequestURI().getPath().endsWith("consume")) {
                        // Fixture Inventory ingress. Actual movement deduplication is checked in Inventory.
                        data = Map.of("documentId", body.path("sourcePartId").asText());
                    } else if (exchange.getRequestURI().getPath().endsWith("recipe")) {
                        data =
                                Map.of(
                                        "recipes",
                                        List.of(
                                                Map.of(
                                                        "recipeId",
                                                        UUID.randomUUID(),
                                                        "ownerType",
                                                        "PRODUCT_VARIANT",
                                                        "ownerId",
                                                        body.path("variantId").asText(),
                                                        "version",
                                                        1)),
                                        "capture",
                                        Map.of(
                                                "schemaVersion",
                                                2,
                                                "requestId",
                                                body.path("requestId"),
                                                "tenantId",
                                                body.path("tenantId"),
                                                "branchId",
                                                body.path("branchId"),
                                                "variantId",
                                                body.path("variantId"),
                                                "selectedOptionItemIds",
                                                body.path("optionItemIds"),
                                                "toppingOptionItemIds",
                                                List.of(),
                                                "resolvedAt",
                                                Instant.now().toString(),
                                                "status",
                                                "COMPLETE",
                                                "problems",
                                                List.of()));
                    } else {
                        data = Map.of("eventId", body.path("eventId").asText(), "durable", true);
                    }
                    byte[] bytes = JSON.writeValueAsBytes(Map.of("success", true, "data", data));
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
        prerequisites.start();
        // Transparent fault proxy: all decisions/ACKs are from the actual Kitchen receiver.
        forwarding = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        forwarding.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        forwarding.createContext(
                "/receive",
                exchange -> {
                    try {
                        byte[] bytes = exchange.getRequestBody().readAllBytes();
                        String mode = deliveryMode.get();
                        if (mode.equals("REJECT")) {
                            UUID area =
                                    UUID.fromString(
                                            JSON.readTree(bytes).path("prepAreaId").asText());
                            kitchen.root.update(
                                    "update "
                                            + kitchen.schema
                                            + ".prep_areas set is_active=false where id=?",
                                    area);
                        }
                        var request =
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        kitchen.base()
                                                                + "/internal/kitchen/receive"))
                                        .header("Content-Type", "application/json")
                                        .header(
                                                "Authorization",
                                                exchange.getRequestHeaders()
                                                        .getFirst("Authorization"))
                                        .header(
                                                "X-Tenant-Id",
                                                exchange.getRequestHeaders()
                                                        .getFirst("X-Tenant-Id"))
                                        .header(
                                                "X-Branch-Id",
                                                exchange.getRequestHeaders()
                                                        .getFirst("X-Branch-Id"))
                                        .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                                        .build();
                        var received = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
                        forwarded.countDown();
                        if (mode.equals("LOST_ACK")
                                && deliveryMode.compareAndSet("LOST_ACK", "PASS")) {
                            exchange.close();
                            return;
                        }
                        if (mode.equals("HOLD")) {
                            release.await(15, TimeUnit.SECONDS);
                        }
                        exchange.getResponseHeaders().add("Content-Type", "application/json");
                        exchange.sendResponseHeaders(received.statusCode(), received.body().length);
                        exchange.getResponseBody().write(received.body());
                    } catch (Exception failure) {
                        exchange.close();
                    } finally {
                        exchange.close();
                    }
                });
        forwarding.start();
        String qa =
                "http://127.0.0.1:" + prerequisites.getAddress().getPort() + "/qa-prerequisite/";
        order.extra.put("SPRING_PROFILES_ACTIVE", "local");
        order.extra.put("ORDER_DEP_INVENTORY_CONSUME_URL", qa + "consume");
        order.extra.put("ORDER_DEP_INVENTORY_SECRET", token());
        order.extra.put("ORDER_GATEWAY_SECRET", GATEWAY);
        order.extra.put("ORDER_JOB_SCOPES", TENANT + ":" + BRANCH);
        order.extra.put(
                "ORDER_OUTBOX_AUTHORITIES", TENANT + ":" + BRANCH + ":" + ACTOR + ":CASHIER");
        order.extra.put("ORDER_CONTACT_CLEANUP_AUTHORITIES", "");
        order.extra.put("ORDER_OUTBOX_POLL_MS", "100");
        order.extra.put("ORDER_OUTBOX_MAX_ATTEMPTS", "2");
        order.extra.put(
                "ORDER_DEPENDENCIES_CATALOG_SALES_QUOTE_V2_URL",
                catalog.base() + "/internal/catalog/v2/sales-quote");
        order.extra.put("ORDER_DEPENDENCIES_CATALOG_SERVICE_CREDENTIAL", CREDENTIAL);
        order.extra.put(
                "ORDER_DEPENDENCIES_KITCHEN_ROUTE_ITEMS_V2_URL",
                kitchen.base() + "/internal/v2/kitchen/route-items");
        order.extra.put("ORDER_DEPENDENCIES_KITCHEN_SERVICE_CREDENTIAL", KREDENTIAL);
        order.extra.put(
                "ORDER_DEP_KITCHEN_RECEIVE_URL",
                "http://127.0.0.1:" + forwarding.getAddress().getPort() + "/receive");
        order.extra.put("ORDER_DEP_CASHFLOW_VERIFY_SHIFT_URL", qa + "shift");
        order.extra.put("ORDER_DEP_TABLE_VERIFY_TABLE_URL", qa + "table");
        order.extra.put("ORDER_DEP_TABLE_RECEIVE_URL", qa + "ack");
        order.extra.put("ORDER_DEP_CASHFLOW_RECEIVE_URL", qa + "ack");
        order.extra.put("ORDER_DEP_BRANCH_TAKEAWAY_POLICY_URL", qa + "policy");
        order.extra.put("ORDER_DEP_BRANCH_SECRET", token());
        order.extra.put("ORDER_DEP_KITCHEN_RECEIVE_TAKEAWAY_URL",
                kitchen.base() + "/internal/kitchen/receive-takeaway");
        order.extra.put("ORDER_DEP_RECIPE_REFERENCE_SET_V2_URL", qa + "recipe");
        order.extra.put("ORDER_DEP_RECIPE_SERVICE_CREDENTIAL", RREDENTIAL);
        order.start();
        for (var provider : List.of(catalog, kitchen, order)) {
            var exported =
                    HTTP.send(
                            HttpRequest.newBuilder(URI.create(provider.base() + "/v3/api-docs"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(exported.statusCode()).isEqualTo(200);
            Files.writeString(
                    runDirectory.resolve(provider.module + "-openapi.json"), exported.body());
        }
    }

    @AfterAll
    static void stop() throws Exception {
        release.countDown();
        if (forwarding != null) {
            forwarding.stop(0);
        }
        if (prerequisites != null) {
            prerequisites.stop(0);
        }
        for (var provider : OWNED.reversed()) {
            provider.stop();
        }
        HTTP.close();
        for (var provider : OWNED.reversed()) {
            if (!provider.ownsDatabase) {
                continue;
            }
            provider.root.execute("drop schema if exists " + provider.schema + " cascade");
            provider.root.execute("drop role if exists " + provider.role);
            Files.deleteIfExists(provider.registry);
            Files.deleteIfExists(
                    provider.registry.resolveSibling(provider.registry.getFileName() + ".next"));
        }
    }

    @BeforeEach
    void fixture() throws Exception {
        refreshRegistry();
        deliveryMode.set("PASS");
        forwarded = new CountDownLatch(1);
        release = new CountDownLatch(1);
        category = UUID.randomUUID();
        product = UUID.randomUUID();
        variant = UUID.randomUUID();
        catalog.root.update(
                "insert into "
                        + catalog.schema
                        + ".categories(id,tenant_id,category_code,category_name) values(?,?,?,?)",
                category,
                TENANT,
                category.toString().substring(0, 20),
                "Routing QA");
        catalog.root.update(
                "insert into "
                        + catalog.schema
                        + ".products(id,tenant_id,category_id,product_code,product_name,price,unit)"
                        + " values(?,?,?,?,?,10,'cup')",
                product,
                TENANT,
                category,
                product.toString(),
                "Routing QA");
        catalog.root.update(
                "insert into "
                        + catalog.schema
                        + ".product_variants(id,tenant_id,product_id,size_code,size_name,base_price)"
                        + " values(?,?,?,'M','M',10)",
                variant,
                TENANT,
                product);
        kitchen.root.update("update " + kitchen.schema + ".prep_areas set is_default=false");
        productArea = area(false);
        categoryArea = area(false);
        defaultArea = area(true);
        mapping("PRODUCT", product, productArea);
        mapping("CATEGORY", category, categoryArea);
        // Docs readiness does not exercise cold authentication/JPA query initialization.
        // Read-only owner probes happen in setup, without retries or business mutations;
        // all scenario assertions and the production dependency timeout stay unchanged.
        data(
                service(
                        catalog,
                        "/internal/catalog/v2/sales-quote",
                        quoteRequest(),
                        CREDENTIAL,
                        TENANT,
                        BRANCH),
                200);
        assertThat(routed()).isEqualTo(productArea);
    }

    UUID area(boolean fallback) {
        UUID id = UUID.randomUUID();
        kitchen.root.update(
                "insert into "
                        + kitchen.schema
                        + ".prep_areas(id,tenant_id,branch_id,area_code,area_name,is_default)"
                        + " values(?,?,?,?,?,?)",
                id,
                TENANT,
                BRANCH,
                id.toString().substring(0, 20),
                "QA",
                fallback);
        return id;
    }

    void mapping(String type, UUID target, UUID station) {
        kitchen.root.update(
                "insert into "
                        + kitchen.schema
                        + ".prep_area_product_mappings(id,tenant_id,branch_id,prep_area_id,target_type,target_id)"
                        + " values(?,?,?,?,?,?)",
                UUID.randomUUID(),
                TENANT,
                BRANCH,
                station,
                type,
                target);
    }

    ObjectNode quoteRequest() {
        var body =
                JSON.createObjectNode()
                        .put("schemaVersion", 2)
                        .put("requestId", UUID.randomUUID().toString())
                        .put("tenantId", TENANT.toString())
                        .put("branchId", BRANCH.toString())
                        .put("variantId", variant.toString())
                        .put("quantity", 1);
        body.putArray("optionItemIds");
        return body;
    }

    ObjectNode routeRequest() {
        var body =
                JSON.createObjectNode()
                        .put("schemaVersion", 2)
                        .put("requestId", UUID.randomUUID().toString())
                        .put("tenantId", TENANT.toString())
                        .put("branchId", BRANCH.toString());
        body.putArray("items")
                .addObject()
                .put("itemKey", UUID.randomUUID().toString())
                .put("productId", product.toString())
                .put("categoryId", category.toString());
        return body;
    }

    static HttpResponse<String> service(
            Provider provider,
            String path,
            Object body,
            String bearer,
            UUID tenant,
            UUID branch,
            String... headers)
            throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create(provider.base() + path))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json")
                        .header("X-Tenant-Id", tenant.toString())
                        .header("X-Branch-Id", branch.toString());
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        return HTTP.send(
                request.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> route() throws Exception {
        return service(
                kitchen,
                "/internal/v2/kitchen/route-items",
                routeRequest(),
                KREDENTIAL,
                TENANT,
                BRANCH);
    }

    static JsonNode data(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return JSON.readTree(response.body()).path("data");
    }

    UUID routed() throws Exception {
        return UUID.fromString(data(route(), 200).path("items").get(0).path("prepAreaId").asText());
    }

    static void code(HttpResponse<String> response, int status, String expected) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(JSON.readTree(response.body()).path("errors").path("errorCode").asText())
                .isEqualTo(expected);
    }

    static HttpResponse<String> orderCall(
            String method, String path, Object body, int version, String key) throws Exception {
        return orderCall(method, path, body, version, key, "CASHIER");
    }

    static HttpResponse<String> orderCall(
            String method, String path, Object body, int version, String key, String role) throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create(order.base() + "/api/v1/orders" + path))
                        .timeout(Duration.ofSeconds(20))
                        .header("Content-Type", "application/json")
                        .header("X-Internal-Secret", GATEWAY)
                        .header("X-Tenant-Id", TENANT.toString())
                        .header("X-Branch-Id", BRANCH.toString())
                        .header("X-User-Id", ACTOR.toString())
                        .header("X-User-Role", role)
                        .header("Idempotency-Key", key)
                        .header("If-Match", "\"" + version + "\"");
        return HTTP.send(
                request.method(
                                method,
                                body == null
                                        ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofString(
                                                JSON.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    UUID create() throws Exception {
        UUID id = UUID.randomUUID();
        data(
                orderCall(
                        "POST",
                        "",
                        Map.of(
                                "orderId",
                                id,
                                "shiftId",
                                SHIFT,
                                "tableId",
                                UUID.randomUUID(),
                                "source",
                                "POS"),
                        0,
                        UUID.randomUUID().toString()),
                201);
        return id;
    }

    Map<String, Object> item() {
        return Map.of("variantId", variant, "quantity", 1, "optionItemIds", List.of());
    }

    record Draft(UUID orderId, UUID itemId, int version) {}

    Draft draft() throws Exception {
        UUID id = create();
        var result =
                data(
                                orderCall(
                                        "POST",
                                        "/" + id + "/items",
                                        item(),
                                        0,
                                        UUID.randomUUID().toString()),
                                200)
                        .path("order");
        return new Draft(
                id,
                UUID.fromString(result.path("items").get(0).path("orderItemId").asText()),
                result.path("version").asInt());
    }

    HttpResponse<String> send(Draft draft) throws Exception {
        return orderCall(
                "POST",
                "/" + draft.orderId + "/send-to-kitchen",
                Map.of("orderItemIds", List.of(draft.itemId)),
                draft.version,
                UUID.randomUUID().toString());
    }

    ObjectNode receipt(UUID station) {
        var event =
                JSON.createObjectNode()
                        .put("eventId", UUID.randomUUID().toString())
                        .put("orderId", UUID.randomUUID().toString())
                        .put("batchId", UUID.randomUUID().toString())
                        .put("ticketId", UUID.randomUUID().toString())
                        .put("prepAreaId", station.toString())
                        .put("committedAt", Instant.now().toString());
        UUID item = UUID.randomUUID();
        event.putArray("parts")
                .addObject()
                .put("partId", UUID.randomUUID().toString())
                .put("orderItemId", item.toString())
                .put("ticketId", event.path("ticketId").asText())
                .put("prepAreaId", station.toString())
                .put("quantity", 1)
                .put("committedAt", event.path("committedAt").asText())
                .putObject("references")
                .putArray("references");
        var line =
                event.putArray("items")
                        .addObject()
                        .put("orderItemId", item.toString())
                        .put("quantity", 1)
                        .put("progress", "SENT")
                        .put("addedAt", Instant.now().toString());
        line.putObject("quote")
                .put("variantId", variant.toString())
                .put("prepAreaId", station.toString())
                .put("productName", "QA");
        return event;
    }

    HttpResponse<String> receive(ObjectNode event) throws Exception {
        return service(kitchen, "/internal/kitchen/receive", event, KREDENTIAL, TENANT, BRANCH);
    }

    @Test
    void productCategoryAndConfiguredDefaultPrecedence() throws Exception {
        assertThat(routed()).isEqualTo(productArea);
        kitchen.root.update(
                "delete from " + kitchen.schema + ".prep_area_product_mappings where target_id=?",
                product);
        assertThat(routed()).isEqualTo(categoryArea);
        kitchen.root.update(
                "delete from " + kitchen.schema + ".prep_area_product_mappings where target_id=?",
                category);
        assertThat(routed()).isEqualTo(defaultArea);
    }

    @Test
    void missingAmbiguousAndInactiveRoutingFailClosed() throws Exception {
        kitchen.root.update(
                "delete from "
                        + kitchen.schema
                        + ".prep_area_product_mappings where target_id in (?,?)",
                product,
                category);
        kitchen.root.update("update " + kitchen.schema + ".prep_areas set is_default=false");
        code(
                route(),
                409,
                "ROUTING_NOT_CONFIGURED"); // Several active arbitrary stations cannot become a
        // default.
        kitchen.root.update(
                "update " + kitchen.schema + ".prep_areas set is_default=true where id in (?,?)",
                productArea,
                defaultArea);
        code(route(), 409, "ROUTING_AMBIGUOUS");
        kitchen.root.update(
                "update " + kitchen.schema + ".prep_areas set is_active=false where id in (?,?)",
                productArea,
                defaultArea);
        code(route(), 409, "ROUTING_NOT_CONFIGURED");
    }

    @Test
    void serviceCredentialsEnforceIdentityPurposeScopeAndNoFallback() throws Exception {
        String path = "/internal/v2/kitchen/route-items";
        code(
                service(kitchen, path, routeRequest(), null, TENANT, BRANCH),
                401,
                "SERVICE_AUTH_REQUIRED");
        code(
                service(kitchen, path, routeRequest(), token(), TENANT, BRANCH),
                401,
                "SERVICE_AUTH_REQUIRED");
        code(
                service(kitchen, path, routeRequest(), CREDENTIAL, TENANT, BRANCH),
                401,
                "SERVICE_AUTH_REQUIRED");
        code(
                service(kitchen, path, routeRequest(), KREDENTIAL, UUID.randomUUID(), BRANCH),
                403,
                "SERVICE_SCOPE_FORBIDDEN");
        code(
                service(kitchen, path, routeRequest(), KREDENTIAL, TENANT, UUID.randomUUID()),
                403,
                "SERVICE_SCOPE_FORBIDDEN");
        code(
                service(
                        kitchen,
                        path,
                        routeRequest(),
                        token(),
                        TENANT,
                        BRANCH,
                        "X-Internal-Secret",
                        LEGACY),
                401,
                "SERVICE_AUTH_REQUIRED");
        code(
                service(
                        kitchen,
                        path,
                        routeRequest(),
                        KREDENTIAL,
                        TENANT,
                        BRANCH,
                        "X-User-Role",
                        "OWNER"),
                401,
                "SERVICE_AUTH_REQUIRED");
        Instant now = Instant.now();
        registry(
                kitchen,
                List.of(
                        grant(
                                KREDENTIAL,
                                kitchen.module,
                                List.of("KITCHEN_TICKET_RECEIVE_DINE_IN"),
                                true,
                                now.minusSeconds(60),
                                now.plusSeconds(300))),
                now.plusSeconds(290));
        code(route(), 403, "PURPOSE_FORBIDDEN");
        registry(
                kitchen,
                List.of(
                        grant(
                                KREDENTIAL,
                                kitchen.module,
                                KITCHEN_ACTIONS,
                                true,
                                now.minusSeconds(600),
                                now.minusSeconds(1))),
                now.plusSeconds(290));
        code(route(), 401, "SERVICE_AUTH_REQUIRED");
    }

    @Test
    void rotationRevocationAndRegistryExpiryFailClosed() throws Exception {
        Instant now = Instant.now();
        String rotated = token();
        var old =
                grant(
                        KREDENTIAL,
                        kitchen.module,
                        KITCHEN_ACTIONS,
                        true,
                        now.minusSeconds(60),
                        now.plusSeconds(3600));
        var next =
                grant(
                        rotated,
                        kitchen.module,
                        KITCHEN_ACTIONS,
                        true,
                        now.minusSeconds(1),
                        now.plusSeconds(7200));
        registry(kitchen, List.of(old, next), now.plusSeconds(290));
        data(route(), 200);
        data(
                service(
                        kitchen,
                        "/internal/v2/kitchen/route-items",
                        routeRequest(),
                        rotated,
                        TENANT,
                        BRANCH),
                200);
        data(
                service(
                        kitchenReplica,
                        "/internal/v2/kitchen/route-items",
                        routeRequest(),
                        KREDENTIAL,
                        TENANT,
                        BRANCH),
                200);
        registry(
                kitchen,
                List.of(
                        grant(
                                KREDENTIAL,
                                kitchen.module,
                                KITCHEN_ACTIONS,
                                false,
                                now.minusSeconds(60),
                                now.plusSeconds(3600)),
                        next),
                now.plusSeconds(290));
        code(route(), 401, "SERVICE_AUTH_REQUIRED");
        code(
                service(
                        kitchenReplica,
                        "/internal/v2/kitchen/route-items",
                        routeRequest(),
                        KREDENTIAL,
                        TENANT,
                        BRANCH),
                401,
                "SERVICE_AUTH_REQUIRED");
        assertThat(Duration.between(now, Instant.now())).isLessThan(Duration.ofMinutes(5));
        data(
                service(
                        kitchen,
                        "/internal/v2/kitchen/route-items",
                        routeRequest(),
                        rotated,
                        TENANT,
                        BRANCH),
                200);
        registry(kitchen, List.of(next), now.minusSeconds(1));
        code(route(), 503, "SERVICE_TRUST_UNAVAILABLE");
        code(
                service(
                        kitchenReplica,
                        "/internal/v2/kitchen/route-items",
                        routeRequest(),
                        rotated,
                        TENANT,
                        BRANCH),
                503,
                "SERVICE_TRUST_UNAVAILABLE");
        registry(
                kitchen,
                List.of(
                        grant(
                                rotated,
                                kitchen.module,
                                KITCHEN_ACTIONS,
                                true,
                                now.minusSeconds(1),
                                now.plus(Duration.ofDays(31)))),
                now.plusSeconds(290));
        code(route(), 503, "SERVICE_TRUST_UNAVAILABLE");
    }

    @Test
    void catalogFactsAreScopedAndCorrelated() throws Exception {
        var request = quoteRequest();
        var quote =
                data(
                        service(
                                catalog,
                                "/internal/catalog/v2/sales-quote",
                                request,
                                CREDENTIAL,
                                TENANT,
                                BRANCH),
                        200);
        assertThat(quote.path("requestId").asText()).isEqualTo(request.path("requestId").asText());
        assertThat(quote.path("productId").asText()).isEqualTo(product.toString());
        assertThat(quote.path("categoryId").asText()).isEqualTo(category.toString());
        assertThat(quote.has("prepAreaId")).isFalse();
        request.put("tenantId", UUID.randomUUID().toString());
        code(
                service(
                        catalog,
                        "/internal/catalog/v2/sales-quote",
                        request,
                        CREDENTIAL,
                        TENANT,
                        BRANCH),
                403,
                "SERVICE_SCOPE_FORBIDDEN");
        catalog.root.update(
                "update " + catalog.schema + ".categories set tenant_id=? where id=?",
                UUID.randomUUID(),
                category);
        assertThat(
                        service(
                                        catalog,
                                        "/internal/catalog/v2/sales-quote",
                                        quoteRequest(),
                                        CREDENTIAL,
                                        TENANT,
                                        BRANCH)
                                .statusCode())
                .isNotEqualTo(200);
    }

    @Test
    void persistedRouteAgreesAcrossThreeProviders() throws Exception {
        var draft = draft();
        var result = data(send(draft), 202);
        UUID operation = UUID.fromString(result.path("operationId").asText());
        await(
                () ->
                        kitchen.root.queryForObject(
                                        "select count(*) from "
                                                + kitchen.schema
                                                + ".kitchen_tickets where order_id=?",
                                        Integer.class,
                                        draft.orderId)
                                == 1,
                20,
                "actual Kitchen receipt");
        // A durable receipt alone does not certify no-KDS mode.
        assertNoConsumptionQueued(draft.orderId);
        String payload =
                order.root.queryForObject(
                        "select payload::text from "
                                + order.schema
                                + ".order_outbox where order_id=? and target='KITCHEN'",
                        String.class,
                        draft.orderId);
        var event = JSON.readTree(payload);
        UUID eventId = UUID.fromString(event.path("eventId").asText());
        assertThat(event.path("prepAreaId").asText()).isEqualTo(productArea.toString());
        assertThat(event.path("parts").get(0).path("prepAreaId").asText())
                .isEqualTo(productArea.toString());
        assertThat(event.path("items").get(0).path("quote").path("prepAreaId").asText())
                .isEqualTo(productArea.toString());
        assertThat(
                        order.root.queryForObject(
                                "select prep_area_id from "
                                        + order.schema
                                        + ".order_send_parts where order_id=?",
                                UUID.class,
                                draft.orderId))
                .isEqualTo(productArea);
        assertThat(
                        kitchen.root.queryForObject(
                                "select prep_area_id from "
                                        + kitchen.schema
                                        + ".kitchen_tickets where event_id=?",
                                UUID.class,
                                eventId))
                .isEqualTo(productArea);
        await(
                () ->
                        order.root.queryForObject(
                                "select acknowledged_at is not null from "
                                        + order.schema
                                        + ".order_outbox where event_id=?",
                                Boolean.class,
                                eventId),
                10,
                "durable ACK");
        assertThat(
                        data(
                                        orderCall(
                                                "GET",
                                                "/" + draft.orderId + "/operations/" + operation,
                                                null,
                                                0,
                                                "read"),
                                        200)
                                .toString())
                .contains("ACKNOWLEDGED");
    }

    @Test
    void routeChangeRequiresConfirmationBeforeFirstSend() throws Exception {
        var draft = draft();
        kitchen.root.update(
                "update "
                        + kitchen.schema
                        + ".prep_area_product_mappings set prep_area_id=? where target_id=?",
                categoryArea,
                product);
        code(send(draft), 409, "PRICE_CONFIRMATION_REQUIRED");
        assertThat(
                        order.root.queryForObject(
                                "select count(*) from "
                                        + order.schema
                                        + ".order_send_parts where order_id=?",
                                Integer.class,
                                draft.orderId))
                .isZero();
        var replaced =
                data(
                                orderCall(
                                        "PUT",
                                        "/" + draft.orderId + "/items/" + draft.itemId,
                                        item(),
                                        draft.version,
                                        UUID.randomUUID().toString()),
                                200)
                        .path("order");
        data(send(new Draft(draft.orderId, draft.itemId, replaced.path("version").asInt())), 202);
    }

    @Test
    void committedOrderReplayPreservesRouteWithoutCallingLiveProviders() throws Exception {
        var draft = draft();
        String key = UUID.randomUUID().toString();
        var input = Map.of("orderItemIds", List.of(draft.itemId));
        var first =
                data(
                        orderCall(
                                "POST",
                                "/" + draft.orderId + "/send-to-kitchen",
                                input,
                                draft.version,
                                key),
                        202);
        String payload =
                order.root.queryForObject(
                        "select payload::text from "
                                + order.schema
                                + ".order_outbox where order_id=? and target='KITCHEN'",
                        String.class,
                        draft.orderId);
        kitchen.root.update(
                "update "
                        + kitchen.schema
                        + ".prep_area_product_mappings set prep_area_id=? where target_id=?",
                categoryArea,
                product);
        registry(catalog, List.of(), Instant.now().minusSeconds(1));
        var replay =
                data(
                        orderCall(
                                "POST",
                                "/" + draft.orderId + "/send-to-kitchen",
                                input,
                                draft.version,
                                key),
                        202);
        assertThat(replay).isEqualTo(first);
        assertThat(
                        order.root.queryForObject(
                                "select payload::text from "
                                        + order.schema
                                        + ".order_outbox where order_id=? and target='KITCHEN'",
                                String.class,
                                draft.orderId))
                .isEqualTo(payload);
    }

    @Test
    void missingAndAmbiguousRoutesDoNotPersistFailedMutationOrReplay() throws Exception {
        UUID id = create();
        String key = UUID.randomUUID().toString();
        int outboxBefore =
                order.root.queryForObject(
                        "select count(*) from " + order.schema + ".order_outbox where order_id=?",
                        Integer.class,
                        id);
        kitchen.root.update(
                "delete from "
                        + kitchen.schema
                        + ".prep_area_product_mappings where target_id in (?,?)",
                product,
                category);
        kitchen.root.update("update " + kitchen.schema + ".prep_areas set is_default=false");
        code(orderCall("POST", "/" + id + "/items", item(), 0, key), 409, "ROUTING_NOT_CONFIGURED");
        kitchen.root.update(
                "update " + kitchen.schema + ".prep_areas set is_default=true where id in (?,?)",
                productArea,
                defaultArea);
        code(orderCall("POST", "/" + id + "/items", item(), 0, key), 409, "ROUTING_AMBIGUOUS");
        assertThat(
                        order.root.queryForObject(
                                "select count(*) from "
                                        + order.schema
                                        + ".order_items where order_id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        order.root.queryForObject(
                                "select count(*) from "
                                        + order.schema
                                        + ".order_outbox where order_id=?",
                                Integer.class,
                                id))
                .isEqualTo(outboxBefore);
        kitchen.root.update(
                "update " + kitchen.schema + ".prep_areas set is_default=false where id=?",
                productArea);
        data(
                orderCall("POST", "/" + id + "/items", item(), 0, key),
                200); // Same failed request identity was not remembered as success/conflict.
    }

    @Test
    void legacyAndNewValidationProfilesCannotBypassEachOther() throws Exception {
        var request = quoteRequest();
        code(
                service(
                        catalog,
                        "/internal/catalog/v2/sales-quote",
                        request,
                        null,
                        TENANT,
                        BRANCH,
                        "X-Internal-Secret",
                        LEGACY),
                401,
                "SERVICE_AUTH_REQUIRED");
        code(
                service(
                        catalog,
                        "/internal/catalog/v2/sales-quote",
                        request,
                        CREDENTIAL,
                        TENANT,
                        BRANCH,
                        "X-Internal-Secret",
                        LEGACY),
                401,
                "SERVICE_AUTH_REQUIRED");
        assertThat(
                        service(
                                        catalog,
                                        "/internal/catalog/sales-quote",
                                        item(),
                                        CREDENTIAL,
                                        TENANT,
                                        BRANCH)
                                .statusCode())
                .isEqualTo(401);
        var event = receipt(productArea);
        code(
                service(
                        kitchen,
                        "/internal/kitchen/receive",
                        event,
                        token(),
                        TENANT,
                        BRANCH,
                        "X-Internal-Secret",
                        LEGACY),
                401,
                "SERVICE_AUTH_REQUIRED");
        UUID id = UUID.fromString(event.path("eventId").asText());
        assertThat(kitchen.count("kitchen_inbox", id)).isZero();
    }

    @Test
    void exactReplayPrecedesLiveTargetValidation() throws Exception {
        var event = receipt(productArea);
        data(receive(event), 200);
        kitchen.root.update(
                "update " + kitchen.schema + ".prep_areas set is_active=false where id=?",
                productArea);
        data(receive(event), 200);
        UUID id = UUID.fromString(event.path("eventId").asText());
        assertThat(kitchen.count("kitchen_tickets", id)).isEqualTo(1);
        assertThat(kitchen.count("kitchen_inbox", id)).isEqualTo(1);
        assertThat(
                        proofHex(
                                kitchen.root.queryForObject(
                                        "select payload_hash from "
                                                + kitchen.schema
                                                + ".kitchen_inbox where event_id=?",
                                        String.class,
                                        id)))
                .matches("[a-f0-9]{64}");
    }

    @Test
    void conflictingReplayAndLegacyReconciliationNeverAck() throws Exception {
        var event = receipt(productArea);
        data(receive(event), 200);
        var changed = event.deepCopy().put("orderId", UUID.randomUUID().toString());
        code(receive(changed), 409, "EVENT_CONTENT_CONFLICT");
        ((ObjectNode) changed.path("parts").get(0)).put("quantity", 2);
        code(receive(changed), 409, "EVENT_CONTENT_CONFLICT");
        UUID id = UUID.fromString(event.path("eventId").asText());
        kitchen.root.update(
                "update "
                        + kitchen.schema
                        + ".kitchen_inbox set payload_hash='legacy-short-proof' where event_id=?",
                id);
        code(receive(event), 409, "LEGACY_REPLAY_RECONCILIATION_REQUIRED");
        assertThat(
                        kitchen.root.queryForObject(
                                "select payload_hash from "
                                        + kitchen.schema
                                        + ".kitchen_inbox where event_id=?",
                                String.class,
                                id))
                .isEqualTo("legacy-short-proof");
    }

    private static final UUID PREP_ACTOR = UUID.randomUUID();

    private int configureStation(String mode, String actor) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(kitchen.base() + "/api/v1/kitchen/prep-areas/" + productArea))
                .header("Content-Type", "application/json").header("X-Internal-Secret", GATEWAY)
                .header("X-Tenant-Id", TENANT.toString()).header("X-Branch-Id", BRANCH.toString())
                .header("X-User-Id", ACTOR.toString()).header("X-User-Role", actor)
                .PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("serviceMode", mode))))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    void manualDiningLineKeepsModeAndConsumesOnceOnReceipt() throws Exception {
        assertThat(configureStation("MANUAL", "MANAGER")).isEqualTo(403);
        assertThat(configureStation("PRINTER", "OWNER")).isEqualTo(400);
        assertThat(configureStation("MANUAL", "OWNER")).isEqualTo(200);
        UUID id = UUID.randomUUID();
        UUID table = UUID.randomUUID();
        String path = "/" + id;
        data(orderCall("POST", "", Map.of("orderId", id, "shiftId", SHIFT,
                "tableId", table, "source", "WAITER_TABLET"), 0, UUID.randomUUID().toString(), "WAITER"), 201);
        var added = data(orderCall("POST", path + "/items", item(), 0,
                UUID.randomUUID().toString(), "WAITER"), 200).path("order");
        String line = added.path("items").get(0).path("orderItemId").asText();
        String key = UUID.randomUUID().toString();
        for (int attempt = 0; attempt < 2; attempt++) {
            data(orderCall("POST", path + "/send-to-kitchen", Map.of("orderItemIds", List.of(line)),
                    added.path("version").asInt(), key, "WAITER"), 202);
        }
        await(() -> kitchen.root.queryForObject("select count(*) from " + kitchen.schema
                + ".kitchen_tickets where order_id=?", Integer.class, id) == 1, 20, "waiter dining ticket");
        String tickets = "/orders/" + id + "/tickets";
        var first = kitchenCall(tickets, null, "WAITER").get(0);
        assertThat(configureStation("KDS", "OWNER")).isEqualTo(200);
        var row = first.path("items").get(0);
        assertThat(row.path("serviceMode").asText()).isEqualTo("MANUAL");
        String count = "select count(*) from " + order.schema
                + ".order_outbox where order_id=? and target='INVENTORY' and payload->>'trigger'='SENT_WITHOUT_KDS'";
        await(() -> order.root.queryForObject(count + " and acknowledged_at is not null", Integer.class, id) == 1,
                20, "inventory receipt before manual completion");
        String update = "/items/" + row.path("id").asText() + "/manual-status?target=";
        assertThat(kitchenCall(update + "DONE", null, "WAITER").path("status").asText()).isEqualTo("DONE");
        for (int n = 0; n < 2; n++) {
            assertThat(kitchenCall(update + "SERVED", null, "CASHIER").path("status").asText()).isEqualTo("SERVED");
        }
        assertThat(order.root.queryForObject(count, Integer.class, id)).isOne();
    }

    @Test
    void waiterSeesOnlyConfirmedReadyLineForDiningTable() throws Exception {
        UUID id = UUID.randomUUID();
        UUID table = UUID.randomUUID();
        String path = "/" + id;
        data(orderCall("POST", "", Map.of("orderId", id, "shiftId", SHIFT,
                "tableId", table, "source", "WAITER_TABLET"), 0, UUID.randomUUID().toString(), "WAITER"), 201);
        var added = data(orderCall("POST", path + "/items", item(), 0,
                UUID.randomUUID().toString(), "WAITER"), 200).path("order");
        String line = added.path("items").get(0).path("orderItemId").asText();
        String key = UUID.randomUUID().toString();
        for (int attempt = 0; attempt < 2; attempt++) {
            data(orderCall("POST", path + "/send-to-kitchen", Map.of("orderItemIds", List.of(line)),
                    added.path("version").asInt(), key, "WAITER"), 202);
        }
        await(() -> kitchen.root.queryForObject("select count(*) from " + kitchen.schema
                + ".kitchen_tickets where order_id=?", Integer.class, id) == 1, 20, "waiter dining ticket");
        String tickets = "/orders/" + id + "/tickets";
        var first = kitchenCall(tickets, null, "WAITER").get(0);
        var manual = HttpRequest.newBuilder(URI.create(kitchen.base() + "/api/v1/kitchen/items/"
                + first.path("items").get(0).path("id").asText() + "/manual-status?target=SERVED"))
                .header("X-Internal-Secret", GATEWAY).header("X-Tenant-Id", TENANT.toString())
                .header("X-Branch-Id", BRANCH.toString()).header("X-User-Id", ACTOR.toString())
                .header("X-User-Role", "WAITER").POST(HttpRequest.BodyPublishers.noBody()).build();
        assertThat(HTTP.send(manual, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(400);
        String update = "/items/" + first.path("items").get(0).path("id").asText() + "/status";
        kitchen.root.update("insert into " + kitchen.schema
                + ".staff_prep_area_assignments(tenant_id,branch_id,user_id,prep_area_id) values(?,?,?,?)",
                TENANT, BRANCH, PREP_ACTOR, productArea);
        kitchenCall(update, "IN_PROGRESS");
        assertThat(kitchenCall(tickets, null, "WAITER").get(0).path("items").get(0)
                .path("status").asText()).isEqualTo("IN_PROGRESS");
        kitchenCall(update, "DONE");
        var ready = kitchenCall(tickets, null, "WAITER");
        assertThat(ready.size()).isOne();
        var ticket = ready.get(0);
        var sale = data(orderCall("GET", path, null, 0, UUID.randomUUID().toString(), "WAITER"), 200);
        for (var view : List.of(ticket, sale)) {
            assertThat(view.path("tenantId").asText()).isEqualTo(TENANT.toString());
            assertThat(view.path("branchId").asText()).isEqualTo(BRANCH.toString());
            assertThat(view.path("tableId").asText()).isEqualTo(table.toString());
            assertThat(view.path("orderId").asText()).isEqualTo(id.toString());
            assertThat(view.path("items").get(0).path("orderItemId").asText()).isEqualTo(line);
        }
        assertThat(ticket.path("items").get(0).path("status").asText()).isEqualTo("DONE");
        assertThat(ticket.path("items").get(0).path("productName").asText()).isEqualTo("Routing QA");
        assertThat(ticket.path("items").get(0).path("variantName").asText()).isEqualTo("M");
        assertThat(ticket.path("tableName").asText()).isEqualTo("Bàn 07");
        var configuration = kitchenCall("/waiter-push", null, "WAITER");
        assertThat(configuration.has("enabled")).isTrue();
        assertThat(configuration.has("privateKey")).isFalse();
        var detail = kitchenCall("/tickets/" + ticket.path("id").asText(), null, "WAITER");
        assertThat(detail.path("items")).isEqualTo(ticket.path("items"));
        assertThat(detail.path("batchId")).isEqualTo(sale.path("batches").get(0).path("batchId"));
        assertThat(sale.path("batches").get(0).path("parts").get(0).path("ticketId").asText())
                .isEqualTo(ticket.path("id").asText());
        // The committed station status feeds waiter readiness; this fixture has no consumption authority.
        assertNoConsumptionQueued(id);
    }

    private static void assertNoConsumptionQueued(UUID orderId) {
        assertThat(order.root.queryForObject("select count(*) from " + order.schema
                + ".order_outbox where tenant_id=? and branch_id=? and order_id=?"
                + " and (target='INVENTORY' or payload->>'action'='CONSUME')",
                Integer.class, TENANT, BRANCH, orderId)).isZero();
    }

    private JsonNode kitchenCall(String path, String status) throws Exception {
        return kitchenCall(path, status, "CASHIER");
    }

    private JsonNode kitchenCall(String path, String status, String reader) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(kitchen.base() + "/api/v1/kitchen" + path))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("X-Internal-Secret", GATEWAY)
                .header("X-Tenant-Id", TENANT.toString())
                .header("X-Branch-Id", BRANCH.toString())
                .header("X-User-Id", (status == null ? ACTOR : PREP_ACTOR).toString())
                .header("X-User-Role", status == null ? reader : "KITCHEN");
        if (path.contains("manual-status")) {
            request.POST(HttpRequest.BodyPublishers.noBody());
        } else if (status != null) {
            request.method("PATCH", HttpRequest.BodyPublishers.ofString(
                    JSON.writeValueAsString(Map.of("targetStatus", status))));
        }
        return data(HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString()), 200);
    }

    @Test
    void paidTakeawayReachesReadyOnceWithMatchingQueueAndParts() throws Exception {
        UUID id = UUID.randomUUID();
        String path = "/" + id;
        var created = data(orderCall("POST", "", Map.of("orderId", id, "shiftId", SHIFT,
                "source", "POS", "orderType", "TAKEAWAY"), 0, UUID.randomUUID().toString()), 201).path("order");
        String number = created.path("queueNo").asText();
        assertThat(number).matches("[0-9]{3,10}");
        var added = data(orderCall("POST", path + "/items", item(), created.path("version").asInt(),
                UUID.randomUUID().toString()), 200).path("order");
        var paid = data(orderCall("POST", path + "/pay", Map.of("paymentMethod", "CASH",
                "amount", added.path("balanceDue")), added.path("version").asInt(),
                UUID.randomUUID().toString()), 200).path("order");
        assertThat(paid.path("status").asText()).isEqualTo("PAID");
        assertNoConsumptionQueued(id);
        var line = paid.path("items").get(0).path("orderItemId").asText();
        String key = UUID.randomUUID().toString();
        for (int attempt = 0; attempt < 2; attempt++) {
            data(orderCall("POST", path + "/send-to-kitchen", Map.of("orderItemIds", List.of(line)),
                    paid.path("version").asInt(), key), 202);
        }
        await(() -> kitchen.root.queryForObject("select count(*) from " + kitchen.schema
                + ".kitchen_tickets where order_id=?", Integer.class, id) == 1, 15, "paid takeaway");
        assertNoConsumptionQueued(id);
        String tickets = "/orders/" + id + "/tickets";
        var first = kitchenCall(tickets, null).get(0);
        assertThat(first.path("status").asText()).isNotEqualTo("READY");
        String update = "/items/" + first.path("items").get(0).path("id").asText() + "/status";
        kitchen.root.update("insert into " + kitchen.schema
                + ".staff_prep_area_assignments(tenant_id,branch_id,user_id,prep_area_id) values(?,?,?,?)",
                TENANT, BRANCH, PREP_ACTOR, productArea);
        kitchenCall(update, "IN_PROGRESS");
        kitchenCall(update, "DONE");
        var ready = kitchenCall(tickets, null);
        assertThat(ready.size()).isOne();
        var ticket = ready.get(0);
        var sale = data(orderCall("GET", path, null, 0, UUID.randomUUID().toString()), 200);
        for (var view : List.of(ticket, sale)) {
            assertThat(view.path("tenantId").asText()).isEqualTo(TENANT.toString());
            assertThat(view.path("branchId").asText()).isEqualTo(BRANCH.toString());
            assertThat(view.path("orderId").asText()).isEqualTo(id.toString());
            assertThat(view.path("orderType").asText()).isEqualTo("TAKEAWAY");
            assertThat(view.path("queueNo").asText()).isEqualTo(number);
        }
        assertThat(sale.path("payments").size()).isOne();
        assertThat(sale.path("batches").size()).isOne();
        var batch = sale.path("batches").get(0);
        assertThat(ticket.path("batchId")).isEqualTo(batch.path("batchId"));
        assertThat(ticket.path("id")).isEqualTo(batch.path("parts").get(0).path("ticketId"));
        assertThat(ticket.path("items").get(0).path("orderItemId").asText()).isEqualTo(line);
        assertThat(ticket.path("items").get(0).path("status").asText()).isEqualTo("DONE");
        assertThat(ticket.path("status").asText()).isEqualTo("READY");
        assertNoConsumptionQueued(id);
    }

    @Test
    void takeawayAndEveryCommittedFieldParticipateInReplayProof() throws Exception {
        var event =
                receipt(productArea)
                        .put("schemaVersion", 2)
                        .put("orderType", "TAKEAWAY")
                        .put("queueNo", "001")
                        .put("businessDate", "2026-11-25");
        data(
                service(
                        kitchen,
                        "/internal/kitchen/receive-takeaway",
                        event,
                        KREDENTIAL,
                        TENANT,
                        BRANCH),
                200);
        data(
                service(
                        kitchen,
                        "/internal/kitchen/receive-takeaway",
                        event,
                        KREDENTIAL,
                        TENANT,
                        BRANCH),
                200);
        var changed = event.deepCopy().put("queueNo", "002");
        code(
                service(
                        kitchen,
                        "/internal/kitchen/receive-takeaway",
                        changed,
                        KREDENTIAL,
                        TENANT,
                        BRANCH),
                409,
                "EVENT_CONTENT_CONFLICT");
        changed = event.deepCopy().put("schemaVersion", 1);
        code(
                service(
                        kitchen,
                        "/internal/kitchen/receive-takeaway",
                        changed,
                        KREDENTIAL,
                        TENANT,
                        BRANCH),
                409,
                "EVENT_CONTENT_CONFLICT");
        changed = event.deepCopy();
        ((ObjectNode) changed.path("items").get(0)).put("createdBy", UUID.randomUUID().toString());
        code(
                service(
                        kitchen,
                        "/internal/kitchen/receive-takeaway",
                        changed,
                        KREDENTIAL,
                        TENANT,
                        BRANCH),
                409,
                "EVENT_CONTENT_CONFLICT");
        UUID id = UUID.fromString(event.path("eventId").asText());
        assertThat(
                        kitchen.root.queryForObject(
                                "select order_type from "
                                        + kitchen.schema
                                        + ".kitchen_tickets where event_id=?",
                                String.class,
                                id))
                .isEqualTo("TAKEAWAY");
        assertReceiveProofCompatibility();
    }

    @Test
    void missingForeignInactiveAndMismatchingNewTargetsHaveNoSideEffects() throws Exception {
        var missing = receipt(UUID.randomUUID());
        code(receive(missing), 409, "ROUTING_NOT_CONFIGURED");
        kitchen.root.update(
                "update " + kitchen.schema + ".prep_areas set tenant_id=? where id=?",
                UUID.randomUUID(),
                productArea);
        var foreign = receipt(productArea);
        code(receive(foreign), 409, "ROUTING_NOT_CONFIGURED");
        kitchen.root.update(
                "update " + kitchen.schema + ".prep_areas set tenant_id=?,branch_id=? where id=?",
                TENANT,
                UUID.randomUUID(),
                productArea);
        code(receive(foreign), 409, "ROUTING_NOT_CONFIGURED");
        kitchen.root.update(
                "update "
                        + kitchen.schema
                        + ".prep_areas set branch_id=?,is_active=false where id=?",
                BRANCH,
                productArea);
        code(receive(foreign), 409, "ROUTING_NOT_CONFIGURED");
        var mismatch = receipt(categoryArea);
        ((ObjectNode) mismatch.path("parts").get(0)).put("prepAreaId", defaultArea.toString());
        code(receive(mismatch), 409, "EVENT_CONTENT_CONFLICT");
        for (var event : List.of(missing, foreign, mismatch)) {
            UUID id = UUID.fromString(event.path("eventId").asText());
            assertThat(kitchen.count("kitchen_tickets", id)).isZero();
            assertThat(kitchen.count("kitchen_inbox", id)).isZero();
        }
    }

    @Test
    void concurrentDuplicatesCreateOneTicket() throws Exception {
        var event = receipt(productArea);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first =
                    pool.submit(
                            () -> {
                                barrier.await();
                                return receive(event);
                            });
            var second =
                    pool.submit(
                            () -> {
                                barrier.await();
                                return receive(event);
                            });
            data(first.get(20, TimeUnit.SECONDS), 200);
            data(second.get(20, TimeUnit.SECONDS), 200);
        }
        UUID id = UUID.fromString(event.path("eventId").asText());
        assertThat(kitchen.count("kitchen_tickets", id)).isEqualTo(1);
        assertThat(kitchen.count("kitchen_inbox", id)).isEqualTo(1);
    }

    @Test
    void receiverRollbackLeavesNoReceipt() throws Exception {
        var event = receipt(productArea);
        ((ObjectNode) event.path("items").get(0)).put("note", "x".repeat(300));
        assertThat(receive(event).statusCode()).isGreaterThanOrEqualTo(400);
        UUID id = UUID.fromString(event.path("eventId").asText());
        assertThat(kitchen.count("kitchen_tickets", id)).isZero();
        assertThat(kitchen.count("kitchen_inbox", id)).isZero();
    }

    @Test
    void realtimeAppearsAfterCommitAndNeverForRollbackOrDeniedTarget() throws Exception {
        var frames = new CopyOnWriteArrayList<String>();
        var connected = new CountDownLatch(1);
        var socket =
                HTTP.newWebSocketBuilder()
                        .buildAsync(
                                URI.create(kitchen.base().replace("http:", "ws:") + "/ws/kitchen"),
                                new WebSocket.Listener() {
                                    final StringBuilder buffer = new StringBuilder();

                                    @Override
                                    public void onOpen(WebSocket webSocket) {
                                        webSocket.request(1);
                                    }

                                    @Override
                                    public CompletionStage<?> onText(
                                            WebSocket webSocket,
                                            CharSequence message,
                                            boolean last) {
                                        buffer.append(message);
                                        if (last) {
                                            String frame = buffer.toString();
                                            buffer.setLength(0);
                                            frames.add(frame);
                                            if (frame.contains("CONNECTED")) {
                                                connected.countDown();
                                            }
                                        }
                                        webSocket.request(1);
                                        return null;
                                    }
                                })
                        .get(10, TimeUnit.SECONDS);
        try {
            // Observe the existing WS profile only; AR-34/37 remain open and unchanged.
            socket.sendText(
                            "CONNECT\naccept-version:1.2\nhost:localhost\nX-Tenant-Id:"
                                    + TENANT
                                    + "\nX-Branch-Id:"
                                    + BRANCH
                                    + "\nX-User-Id:"
                                    + ACTOR
                                    + "\n\n\0",
                            true)
                    .join();
            assertThat(connected.await(5, TimeUnit.SECONDS)).isTrue();
            socket.sendText(
                            "SUBSCRIBE\nid:qa\ndestination:/topic/tenants/"
                                    + TENANT
                                    + "/branches/"
                                    + BRANCH
                                    + "/kitchen\n\n\0",
                            true)
                    .join();
            var positive = receipt(productArea);
            data(receive(positive), 200);
            String positiveTicket = positive.path("ticketId").asText();
            await(
                    () -> frames.stream().anyMatch(frame -> frame.contains(positiveTicket)),
                    5,
                    "committed notification");
            assertThat(
                            kitchen.count(
                                    "kitchen_inbox",
                                    UUID.fromString(positive.path("eventId").asText())))
                    .isEqualTo(1);
            var rolledBack = receipt(productArea);
            ((ObjectNode) rolledBack.path("items").get(0)).put("note", "x".repeat(300));
            assertThat(receive(rolledBack).statusCode()).isGreaterThanOrEqualTo(400);
            var denied = receipt(UUID.randomUUID());
            code(receive(denied), 409, "ROUTING_NOT_CONFIGURED");
            var barrier = receipt(productArea);
            data(receive(barrier), 200);
            await(
                    () ->
                            frames.stream()
                                    .anyMatch(
                                            frame ->
                                                    frame.contains(
                                                            barrier.path("ticketId").asText())),
                    5,
                    "notification barrier");
            assertThat(frames)
                    .noneMatch(
                            frame ->
                                    frame.contains(rolledBack.path("ticketId").asText())
                                            || frame.contains(denied.path("ticketId").asText()));
        } finally {
            socket.abort();
        }
    }

    @Test
    void receiverRejectionIsDurableAndQuarantined() throws Exception {
        var draft = draft();
        deliveryMode.set("REJECT");
        var result = data(send(draft), 202);
        await(
                () ->
                        order.root.queryForObject(
                                        "select count(*) from "
                                                + order.schema
                                                + ".order_outbox where order_id=? and"
                                                + " target='KITCHEN' and quarantined and"
                                                + " acknowledged_at is null and"
                                                + " last_error='ROUTING_NOT_CONFIGURED'",
                                        Integer.class,
                                        draft.orderId)
                                == 1,
                15,
                "real rejection retry/quarantine");
        var row =
                order.root.queryForMap(
                        "select event_id,payload::text,attempts from "
                                + order.schema
                                + ".order_outbox where order_id=? and target='KITCHEN'",
                        draft.orderId);
        assertThat(row.get("attempts")).isEqualTo(2);
        assertThat(kitchen.count("kitchen_inbox", (UUID) row.get("event_id"))).isZero();
        assertThat(JSON.readTree(row.get("payload").toString()).path("prepAreaId").asText())
                .isEqualTo(productArea.toString());
        assertThat(
                        data(
                                        orderCall(
                                                "GET",
                                                "/"
                                                        + draft.orderId
                                                        + "/operations/"
                                                        + result.path("operationId").asText(),
                                                null,
                                                0,
                                                "read"),
                                        200)
                                .toString())
                .contains("ROUTING_NOT_CONFIGURED", "quarantined");
    }

    @Test
    void lostAckReplaysOriginalInstruction() throws Exception {
        var draft = draft();
        deliveryMode.set("LOST_ACK");
        data(send(draft), 202);
        assertThat(forwarded.await(10, TimeUnit.SECONDS)).isTrue();
        await(
                () ->
                        order.root.queryForObject(
                                        "select count(*) from "
                                                + order.schema
                                                + ".order_outbox where order_id=? and"
                                                + " target='KITCHEN' and acknowledged_at is not"
                                                + " null",
                                        Integer.class,
                                        draft.orderId)
                                == 1,
                15,
                "lost ACK retry");
        assertThat(
                        kitchen.root.queryForObject(
                                "select count(*) from "
                                        + kitchen.schema
                                        + ".kitchen_tickets where order_id=?",
                                Integer.class,
                                draft.orderId))
                .isEqualTo(1);
    }

    @Test
    void staleLeaseCannotAcknowledge() throws Exception {
        var draft = draft();
        deliveryMode.set("HOLD");
        data(send(draft), 202);
        assertThat(forwarded.await(10, TimeUnit.SECONDS)).isTrue();
        UUID event =
                order.root.queryForObject(
                        "select event_id from "
                                + order.schema
                                + ".order_outbox where order_id=? and target='KITCHEN'",
                        UUID.class,
                        draft.orderId);
        UUID foreignToken = UUID.randomUUID();
        order.root.update(
                "update "
                        + order.schema
                        + ".order_outbox set lease_token=?,lease_until=current_timestamp+interval"
                        + " '60 seconds' where event_id=?",
                foreignToken,
                event);
        deliveryMode.set("PASS");
        release.countDown();
        await(
                () ->
                        order.root.queryForObject(
                                        "select count(*) from "
                                                + order.schema
                                                + ".order_outbox where event_id=? and lease_token=?"
                                                + " and acknowledged_at is null",
                                        Integer.class,
                                        event,
                                        foreignToken)
                                == 1,
                3,
                "stale lease preserved");
        order.root.update(
                "update "
                        + order.schema
                        + ".order_outbox set lease_until=current_timestamp-interval '1 second'"
                        + " where event_id=?",
                event);
        await(
                () ->
                        order.root.queryForObject(
                                "select acknowledged_at is not null from "
                                        + order.schema
                                        + ".order_outbox where event_id=?",
                                Boolean.class,
                                event),
                15,
                "new lease ACK");
        assertThat(
                        order.root.queryForObject(
                                "select attempts from "
                                        + order.schema
                                        + ".order_outbox where event_id=?",
                                Integer.class,
                                event))
                .isEqualTo(2);
        assertThat(kitchen.count("kitchen_tickets", event)).isEqualTo(1);
    }

    @Test
    void providerOutageDoesNotCreateOrderItem() throws Exception {
        UUID id = create();
        kitchen.stopForRestart();
        try {
            code(
                    orderCall("POST", "/" + id + "/items", item(), 0, UUID.randomUUID().toString()),
                    503,
                    "ROUTING_UNAVAILABLE");
            assertThat(
                            order.root.queryForObject(
                                    "select count(*) from "
                                            + order.schema
                                            + ".order_items where order_id=?",
                                    Integer.class,
                                    id))
                    .isZero();
        } finally {
            refreshRegistry();
            kitchen.start();
        }
    }

    static String proofHex(String proof) {
        assertThat(proof).startsWith("v2:").hasSize(46);
        byte[] digest = Base64.getUrlDecoder().decode(proof.substring(3));
        assertThat(digest).hasSize(32);
        assertThat("v2:" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest))
                .isEqualTo(proof);
        return HexFormat.of().formatHex(digest);
    }

    private void assertReceiveProofCompatibility() throws Exception {
        for (boolean takeaway : List.of(false, true)) {
            for (String display : List.of("standard", "null", "blank")) {
                ObjectNode event = receipt(productArea).put("orderCode", "ORD-PROOF");
                String path = "/internal/kitchen/receive";
                if (takeaway) {
                    path += "-takeaway";
                    event.put("schemaVersion", 2)
                            .put("orderType", "TAKEAWAY")
                            .put("queueNo", "007")
                            .put("businessDate", "2026-12-04");
                } else {
                    event.put("tableId", UUID.randomUUID().toString())
                            .put("tableName", "Original table");
                }
                if (display.equals("null")) {
                    event.putNull("orderCode");
                    if (!takeaway) {
                        event.putNull("tableId");
                        event.putNull("tableName");
                    }
                } else if (display.equals("blank")) {
                    event.put("orderCode", "");
                    if (!takeaway) {
                        event.put("tableName", "");
                    }
                }
                UUID id = UUID.fromString(event.path("eventId").asText());
                JsonNode ack = data(service(kitchen, path, event, KREDENTIAL, TENANT, BRANCH), 200);
                assertThat(ack.path("eventId").asText()).isEqualTo(id.toString());
                assertThat(ack.path("durable").asBoolean()).isTrue();
                String proof =
                        kitchen.root.queryForObject(
                                "select payload_hash from "
                                        + kitchen.schema
                                        + ".kitchen_inbox where event_id=?",
                                String.class,
                                id);
                assertThat(proofHex(proof)).matches("[a-f0-9]{64}");
                data(service(kitchen, path, event, KREDENTIAL, TENANT, BRANCH), 200);
                for (String field :
                        takeaway
                                ? List.of("orderCode")
                                : List.of("tableId", "tableName", "orderCode")) {
                    ObjectNode changed =
                            event.deepCopy()
                                    .put(
                                            field,
                                            field.equals("tableId")
                                                    ? UUID.randomUUID().toString()
                                                    : "Changed accepted content");
                    code(
                            service(kitchen, path, changed, KREDENTIAL, TENANT, BRANCH),
                            409,
                            "EVENT_CONTENT_CONFLICT");
                }
                assertThat(kitchen.count("kitchen_tickets", id)).isEqualTo(1);
                assertThat(kitchen.count("kitchen_inbox", id)).isEqualTo(1);
                assertThat(
                                kitchen.root.queryForObject(
                                        "select payload_hash from "
                                                + kitchen.schema
                                                + ".kitchen_inbox where event_id=?",
                                        String.class,
                                        id))
                        .isEqualTo(proof);

                // Fixture-only historical proof: no full-content version/provenance can be
                // established from 64 hex characters.
                String historical = "0".repeat(64);
                kitchen.root.update(
                        "update "
                                + kitchen.schema
                                + ".kitchen_inbox set payload_hash=? where event_id=?",
                        historical,
                        id);
                code(
                        service(kitchen, path, event, KREDENTIAL, TENANT, BRANCH),
                        409,
                        "LEGACY_REPLAY_RECONCILIATION_REQUIRED");
                assertThat(
                                kitchen.root.queryForObject(
                                        "select payload_hash from "
                                                + kitchen.schema
                                                + ".kitchen_inbox where event_id=?",
                                        String.class,
                                        id))
                        .isEqualTo(historical);
                assertThat(kitchen.count("kitchen_tickets", id)).isEqualTo(1);
                assertThat(kitchen.count("kitchen_inbox", id)).isEqualTo(1);
            }
        }
    }
}
