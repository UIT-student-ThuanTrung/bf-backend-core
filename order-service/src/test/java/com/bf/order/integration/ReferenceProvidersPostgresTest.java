package com.bf.order.integration;

import static com.bf.order.integration.RoutingProvidersPostgresTest.ACTOR;
import static com.bf.order.integration.RoutingProvidersPostgresTest.BRANCH;
import static com.bf.order.integration.RoutingProvidersPostgresTest.CREDENTIAL;
import static com.bf.order.integration.RoutingProvidersPostgresTest.HTTP;
import static com.bf.order.integration.RoutingProvidersPostgresTest.JSON;
import static com.bf.order.integration.RoutingProvidersPostgresTest.KREDENTIAL;
import static com.bf.order.integration.RoutingProvidersPostgresTest.LEGACY;
import static com.bf.order.integration.RoutingProvidersPostgresTest.RREDENTIAL;
import static com.bf.order.integration.RoutingProvidersPostgresTest.SHIFT;
import static com.bf.order.integration.RoutingProvidersPostgresTest.TENANT;
import static com.bf.order.integration.RoutingProvidersPostgresTest.await;
import static com.bf.order.integration.RoutingProvidersPostgresTest.catalog;
import static com.bf.order.integration.RoutingProvidersPostgresTest.code;
import static com.bf.order.integration.RoutingProvidersPostgresTest.data;
import static com.bf.order.integration.RoutingProvidersPostgresTest.grant;
import static com.bf.order.integration.RoutingProvidersPostgresTest.kitchen;
import static com.bf.order.integration.RoutingProvidersPostgresTest.order;
import static com.bf.order.integration.RoutingProvidersPostgresTest.orderCall;
import static com.bf.order.integration.RoutingProvidersPostgresTest.registry;
import static com.bf.order.integration.RoutingProvidersPostgresTest.service;
import static com.bf.order.integration.RoutingProvidersPostgresTest.token;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.order.integration.RoutingProvidersPostgresTest.Draft;
import com.bf.order.integration.RoutingProvidersPostgresTest.Provider;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Four real providers and four owned databases. Only Table/Cashflow/branch prerequisites are QA
 * doubles.
 */
@EnabledIfEnvironmentVariable(named = "RECIPE_TEST_JDBC_URL", matches = ".*/recipe_reference_test")
class ReferenceProvidersPostgresTest {
    static final String PATH = "/internal/recipes/v2/reference-set";
    static final String OWNER_PATH = "/internal/catalog/v2/recipe-owner-context";
    static final String OWNER_CREDENTIAL = token();
    static final String PRODUCT_REFERENCE_CREDENTIAL = token();
    static final String ACCESS_VERIFY_CREDENTIAL = token();
    static final AtomicReference<String> ownerMode = new AtomicReference<>("PASS");
    static final AtomicReference<String> referenceMode = new AtomicReference<>("PASS");
    static final AtomicInteger ownerCalls = new AtomicInteger(),
            referenceCalls = new AtomicInteger();
    static CountDownLatch timeoutRelease = new CountDownLatch(1);
    static Provider recipe;
    static HttpServer ownerProxy, accessAuthority, jwksServer, inventoryStub;
    static Path productReferenceRegistry;
    static KeyPair staffSigningKey;
    RoutingProvidersPostgresTest flow;
    UUID ingredient = UUID.randomUUID();
    UUID group, normal, topping;

    @BeforeAll
    static void start() throws Exception {
        // Reuse the already-owned process, migration, role, transport and cleanup fixtures.
        RoutingProvidersPostgresTest.start();
        productReferenceRegistry =
                RoutingProvidersPostgresTest.runDirectory.resolve(
                        "catalog-recipe-product-reference-grants.json");
        writeProductReferenceRegistry(
                PRODUCT_REFERENCE_CREDENTIAL,
                "recipe-service",
                "CATALOG_RECIPE_PRODUCT_REFERENCE_READ",
                TENANT,
                true,
                Instant.now().minusSeconds(30),
                Instant.now().plusSeconds(7200),
                Instant.now().plusSeconds(240));
        var originalCatalog = catalog;
        var recipeCatalog = new Provider(originalCatalog);
        RoutingProvidersPostgresTest.assertDistinctProviderPorts();
        originalCatalog.stop();
        catalog = recipeCatalog;
        catalog.extra.put(
                "BF_SERVICETRUST_RECIPEPRODUCTREFERENCE_GRANTSFILE",
                productReferenceRegistry.toString());
        order.extra.put(
                "ORDER_DEPENDENCIES_CATALOG_SALES_QUOTE_V2_URL",
                catalog.base() + "/internal/catalog/v2/sales-quote");
        catalog.start();
        recipe = new Provider("recipe-service", "RECIPE");
        var keyGenerator = KeyPairGenerator.getInstance("RSA");
        keyGenerator.initialize(2048);
        staffSigningKey = keyGenerator.generateKeyPair();
        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        jwksServer.createContext(
                "/jwks",
                exchange -> {
                    try {
                        var publicKey = (RSAPublicKey) staffSigningKey.getPublic();
                        respond(
                                exchange,
                                200,
                                JSON.writeValueAsString(
                                        Map.of(
                                                "keys",
                                                List.of(
                                                        Map.of(
                                                                "kty",
                                                                "RSA",
                                                                "use",
                                                                "sig",
                                                                "alg",
                                                                "RS256",
                                                                "kid",
                                                                "recipe-catalog-isolated-qa",
                                                                "n",
                                                                base64Url(
                                                                        publicKey
                                                                                .getModulus()
                                                                                .toByteArray()),
                                                                "e",
                                                                base64Url(
                                                                        publicKey
                                                                                .getPublicExponent()
                                                                                .toByteArray()))))));
                    } catch (Exception failure) {
                        exchange.close();
                    }
                });
        jwksServer.start();
        accessAuthority = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        accessAuthority.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        accessAuthority.createContext(
                "/verify",
                exchange -> {
                    try {
                        var request = JSON.readTree(exchange.getRequestBody().readAllBytes());
                        String bearer = request.path("credential").asText();
                        String method = request.path("method").asText();
                        String path = request.path("path").asText();
                        respond(
                                exchange,
                                200,
                                JSON.writeValueAsString(
                                        Map.of(
                                                "credentialDigest",
                                                        RoutingProvidersPostgresTest.digest(bearer),
                                                "contextDigest",
                                                        RoutingProvidersPostgresTest.digest(
                                                                method + "\n" + path + "\nRECIPE"),
                                                "validForMillis", 900)));
                    } catch (Exception failure) {
                        exchange.close();
                    }
                });
        accessAuthority.start();
        inventoryStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        inventoryStub.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        inventoryStub.createContext(
                "/api/v1/ingredients/",
                exchange -> {
                    try {
                        String ingredientId =
                                exchange.getRequestURI()
                                        .getPath()
                                        .substring(
                                                exchange.getRequestURI().getPath().lastIndexOf('/')
                                                        + 1);
                        respond(
                                exchange,
                                200,
                                JSON.writeValueAsString(
                                        Map.of(
                                                "success",
                                                true,
                                                "code",
                                                200,
                                                "message",
                                                "Success",
                                                "data",
                                                Map.of(
                                                        "ingredientId",
                                                        ingredientId,
                                                        "ingredientCode",
                                                        "QA-ING",
                                                        "name",
                                                        "QA ingredient",
                                                        "baseUnit",
                                                        "g",
                                                        "minStock",
                                                        0,
                                                        "isActive",
                                                        true,
                                                        "kind",
                                                        "RAW"),
                                                "timestamp",
                                                Instant.now())));
                    } catch (Exception failure) {
                        exchange.close();
                    }
                });
        inventoryStub.start();
        ownerProxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ownerProxy.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        ownerProxy.createContext(
                "/owner",
                exchange -> {
                    ownerCalls.incrementAndGet();
                    try {
                        assertThat(exchange.getRequestHeaders().getFirst("X-User-Id")).isNull();
                        assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Secret"))
                                .isNull();
                        if (ownerMode.get().equals("DOWN")) {
                            respond(exchange, 503, "{\"success\":false}");
                            return;
                        }
                        if (ownerMode.get().equals("TIMEOUT")) {
                            timeoutRelease.await(8, TimeUnit.SECONDS);
                        }
                        var received = forward(exchange, catalog.base() + OWNER_PATH);
                        String body = received.body();
                        if (ownerMode.get().equals("CORRELATION") && received.statusCode() == 200) {
                            var changed = (ObjectNode) JSON.readTree(body);
                            ((ObjectNode) changed.path("data"))
                                    .put("requestId", UUID.randomUUID().toString());
                            body = JSON.writeValueAsString(changed);
                        }
                        respond(exchange, received.statusCode(), body);
                    } catch (Exception failure) {
                        exchange.close();
                    }
                });
        ownerProxy.start();
        recipe.extra.put(
                "RECIPE_REFERENCES_CATALOG_OWNER_CONTEXT_URL",
                "http://127.0.0.1:" + ownerProxy.getAddress().getPort() + "/owner");
        recipe.extra.put("RECIPE_REFERENCES_CATALOG_SERVICE_CREDENTIAL", OWNER_CREDENTIAL);
        recipe.extra.put("RECIPE_ORDER_SECRET", LEGACY);
        recipe.extra.put("INVENTORY_RECIPE_SECRET", token());
        recipe.extra.put("RECIPE_INVENTORY_SECRET", token());
        recipe.extra.put("CATALOG_SERVICE_URL", catalog.base());
        recipe.extra.put(
                "RECIPE_CATALOG_PRODUCTREFERENCE_CREDENTIAL", PRODUCT_REFERENCE_CREDENTIAL);
        recipe.extra.put("BF_SERVICETRUST_ENVIRONMENT", "isolated-qa");
        recipe.extra.put("BF_SERVICETRUST_ALLOWLOOPBACKHTTP", "true");
        recipe.extra.put(
                "ACCESS_VERIFY_URI",
                "http://127.0.0.1:" + accessAuthority.getAddress().getPort() + "/verify");
        recipe.extra.put("ACCESS_VERIFY_CREDENTIAL", ACCESS_VERIFY_CREDENTIAL);
        recipe.extra.put(
                "AUTH_JWKS_URI", "http://127.0.0.1:" + jwksServer.getAddress().getPort() + "/jwks");
        // This provider must boot from committed config, never a developer's
        // ignored application-local.yml resource or real Inventory endpoint.
        recipe.extra.put("SPRING_CONFIG_IMPORT", "");
        recipe.extra.put(
                "INVENTORY_SERVICE_URL",
                "http://127.0.0.1:" + inventoryStub.getAddress().getPort());
        refresh();
        recipe.start();
        var prerequisites = RoutingProvidersPostgresTest.prerequisites;
        prerequisites.removeContext("/qa-prerequisite");
        prerequisites.createContext(
                "/qa-prerequisite",
                exchange -> {
                    try {
                        String path = exchange.getRequestURI().getPath();
                        if (path.endsWith("recipe")) {
                            referenceCalls.incrementAndGet();
                            assertThat(exchange.getRequestHeaders().getFirst("X-User-Id")).isNull();
                            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Secret"))
                                    .isNull();
                            var received = forward(exchange, recipe.base() + PATH);
                            String body = received.body();
                            if (referenceMode.get().equals("CORRELATION")
                                    && received.statusCode() == 200) {
                                var changed = (ObjectNode) JSON.readTree(body);
                                ((ObjectNode) changed.path("data").path("capture"))
                                        .put("requestId", UUID.randomUUID().toString());
                                body = JSON.writeValueAsString(changed);
                            }
                            respond(exchange, received.statusCode(), body);
                            return;
                        }
                        var request = JSON.readTree(exchange.getRequestBody().readAllBytes());
                        Object result;
                        if (path.endsWith("shift")) {
                            result =
                                    Map.of(
                                            "shiftId",
                                            SHIFT,
                                            "tenantId",
                                            TENANT,
                                            "branchId",
                                            BRANCH,
                                            "status",
                                            "OPEN");
                        } else if (path.endsWith("table")) {
                            result =
                                    Map.of(
                                            "tableId",
                                            request.path("tableId"),
                                            "tenantId",
                                            TENANT,
                                            "branchId",
                                            BRANCH,
                                            "active",
                                            true,
                                            "status",
                                            "AVAILABLE");
                        } else if (path.endsWith("policy")) {
                            result =
                                    Map.ofEntries(
                                            Map.entry("tenantId", TENANT),
                                            Map.entry("branchId", BRANCH),
                                            Map.entry("takeawayEnabled", true),
                                            Map.entry("timezone", "Asia/Ho_Chi_Minh"),
                                            Map.entry("businessDayStart", "00:00"),
                                            Map.entry("queueStart", 1),
                                            Map.entry("queueLimit", 1000),
                                            Map.entry("revision", "isolated-qa"),
                                            Map.entry("validFrom", Instant.now().minusSeconds(60)),
                                            Map.entry(
                                                    "validUntil", Instant.now().plusSeconds(3600)),
                                            Map.entry("contactPolicyPublished", false));
                        } else {
                            result = Map.of("eventId", request.path("eventId"), "durable", true);
                        }
                        respond(
                                exchange,
                                200,
                                JSON.writeValueAsString(Map.of("success", true, "data", result)));
                    } catch (Exception failure) {
                        exchange.close();
                    }
                });
        order.stop();
        order.extra.put(
                "ORDER_DEP_BRANCH_TAKEAWAY_POLICY_URL",
                "http://127.0.0.1:"
                        + prerequisites.getAddress().getPort()
                        + "/qa-prerequisite/policy");
        order.extra.put("ORDER_DEP_BRANCH_SECRET", token());
        order.extra.put(
                "ORDER_DEP_KITCHEN_RECEIVE_TAKEAWAY_URL",
                kitchen.base() + "/internal/kitchen/receive-takeaway");
        order.start();
        var exported =
                HTTP.send(
                        HttpRequest.newBuilder(URI.create(recipe.base() + "/v3/api-docs"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(exported.statusCode()).isEqualTo(200);
        Files.writeString(
                RoutingProvidersPostgresTest.runDirectory.resolve("recipe-service-openapi.json"),
                exported.body());
    }

    @AfterAll
    static void stop() throws Exception {
        timeoutRelease.countDown();
        if (ownerProxy != null) {
            ownerProxy.stop(0);
        }
        if (accessAuthority != null) {
            accessAuthority.stop(0);
        }
        if (jwksServer != null) {
            jwksServer.stop(0);
        }
        if (inventoryStub != null) {
            inventoryStub.stop(0);
        }
        RoutingProvidersPostgresTest.stop();
    }

    @BeforeEach
    void setup() throws Exception {
        timeoutRelease.countDown();
        timeoutRelease = new CountDownLatch(1);
        ownerMode.set("PASS");
        referenceMode.set("PASS");
        flow = new RoutingProvidersPostgresTest();
        flow.fixture();
        refresh();
        // Read-only functional warmup before any scenario; no retries or weakened production
        // timeouts.
        data(
                service(catalog, OWNER_PATH, request(List.of()), OWNER_CREDENTIAL, TENANT, BRANCH),
                200);
        assertThat(data(read(List.of()), 200).path("capture").path("status").asText())
                .isEqualTo("INCOMPLETE");
    }

    static void refresh() throws Exception {
        refreshProviderRegistries();
        Instant now = Instant.now();
        var ownerGrant =
                grant(
                        OWNER_CREDENTIAL,
                        catalog.module,
                        List.of("CATALOG_RECIPE_OWNER_READ"),
                        true,
                        now.minusSeconds(30),
                        now.plusSeconds(7200));
        ownerGrant.put("serviceId", "recipe-service");
        registry(
                catalog,
                List.of(
                        grant(
                                CREDENTIAL,
                                catalog.module,
                                List.of("CATALOG_SALES_QUOTE"),
                                true,
                                now.minusSeconds(30),
                                now.plusSeconds(7200)),
                        ownerGrant),
                now.plusSeconds(290));
        registry(
                recipe,
                List.of(
                        grant(
                                RREDENTIAL,
                                recipe.module,
                                List.of("RECIPE_ORDER_REFERENCE_READ"),
                                true,
                                now.minusSeconds(30),
                                now.plusSeconds(7200))),
                now.plusSeconds(290));
        writeProductReferenceRegistry(
                PRODUCT_REFERENCE_CREDENTIAL,
                "recipe-service",
                "CATALOG_RECIPE_PRODUCT_REFERENCE_READ",
                TENANT,
                true,
                now.minusSeconds(30),
                now.plusSeconds(7200),
                now.plusSeconds(240));
    }

    private static void refreshProviderRegistries() throws Exception {
        boolean windows = System.getProperty("os.name", "").startsWith("Windows");
        for (int attempt = 0; ; attempt++) {
            try {
                RoutingProvidersPostgresTest.refreshRegistry();
                return;
            } catch (AccessDeniedException transientWindowsFileLock) {
                if (!windows || attempt >= 4) {
                    throw transientWindowsFileLock;
                }
                Thread.sleep(50L << attempt);
            }
        }
    }

    static void writeProductReferenceRegistry(
            String credential,
            String serviceId,
            String action,
            UUID tenant,
            boolean enabled,
            Instant notBefore,
            Instant expiresAt,
            Instant validUntil)
            throws Exception {
        var grant =
                productReferenceGrant(
                        credential, serviceId, action, tenant, enabled, notBefore, expiresAt);
        writeProductReferenceRegistry(List.of(grant), validUntil);
    }

    static Map<String, Object> productReferenceGrant(
            String credential,
            String serviceId,
            String action,
            UUID tenant,
            boolean enabled,
            Instant notBefore,
            Instant expiresAt)
            throws Exception {
        return Map.ofEntries(
                Map.entry(
                        "credentialId",
                        RoutingProvidersPostgresTest.digest(credential).substring(0, 16)),
                Map.entry("verifier", RoutingProvidersPostgresTest.digest(credential)),
                Map.entry("serviceId", serviceId),
                Map.entry("audience", "catalog-service"),
                Map.entry("environment", "isolated-qa"),
                Map.entry("actions", List.of(action)),
                Map.entry(
                        "allowedScopes",
                        List.of(Map.of("scopeType", "TENANT_ONLY", "tenantId", tenant.toString()))),
                Map.entry("notBefore", notBefore.toString()),
                Map.entry("expiresAt", expiresAt.toString()),
                Map.entry("enabled", enabled),
                Map.entry("grantRevision", "qa-recipe-product-reference-1"));
    }

    static void writeProductReferenceRegistry(List<Map<String, Object>> grants, Instant validUntil)
            throws Exception {
        Path next =
                productReferenceRegistry.resolveSibling(
                        productReferenceRegistry.getFileName() + ".next");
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
        Files.move(
                next,
                productReferenceRegistry,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
    }

    static HttpResponse<String> forward(HttpExchange exchange, String url) throws Exception {
        var builder =
                HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json");
        for (String key : List.of("Authorization", "X-Tenant-Id", "X-Branch-Id")) {
            String value = exchange.getRequestHeaders().getFirst(key);
            if (value != null) {
                builder.header(key, value);
            }
        }
        return HTTP.send(
                builder.POST(
                                HttpRequest.BodyPublishers.ofByteArray(
                                        exchange.getRequestBody().readAllBytes()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static void respond(HttpExchange exchange, int status, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    HttpResponse<String> productReference(UUID tenant, String bearer, String... headers)
            throws Exception {
        var request =
                HttpRequest.newBuilder(
                                URI.create(
                                        catalog.base()
                                                + "/internal/catalog/v1/recipe-product-reference/"
                                                + flow.product))
                        .timeout(Duration.ofSeconds(10))
                        .header("X-Request-Id", UUID.randomUUID().toString());
        if (tenant != null) {
            request.header("X-Tenant-Id", tenant.toString());
        }
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        return HTTP.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    static String recipeStaffBearer(UUID tenant, UUID branch, String role) throws Exception {
        Instant now = Instant.now();
        var header =
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(
                                JSON.writeValueAsBytes(
                                        Map.of(
                                                "alg",
                                                "RS256",
                                                "typ",
                                                "JWT",
                                                "kid",
                                                "recipe-catalog-isolated-qa")));
        var claims =
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(
                                JSON.writeValueAsBytes(
                                        Map.ofEntries(
                                                Map.entry("iss", "bf-auth-service"),
                                                Map.entry("sub", UUID.randomUUID().toString()),
                                                Map.entry("jti", UUID.randomUUID().toString()),
                                                Map.entry("iat", now.getEpochSecond()),
                                                Map.entry(
                                                        "exp",
                                                        now.plusSeconds(300).getEpochSecond()),
                                                Map.entry("access_version", 1L),
                                                Map.entry("security_revision", 0L),
                                                Map.entry("tenant_revision", 0L),
                                                Map.entry("access_profile", "STAFF"),
                                                Map.entry("tenant_id", tenant.toString()),
                                                Map.entry("branch_id", branch.toString()),
                                                Map.entry("role", role))));
        String signingInput = header + "." + claims;
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(staffSigningKey.getPrivate());
        signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput
                + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
    }

    static String base64Url(byte[] value) {
        int offset = value.length > 1 && value[0] == 0 ? 1 : 0;
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(Arrays.copyOfRange(value, offset, value.length));
    }

    ObjectNode request(List<UUID> selected) {
        var body =
                JSON.createObjectNode()
                        .put("schemaVersion", 2)
                        .put("requestId", UUID.randomUUID().toString())
                        .put("tenantId", TENANT.toString())
                        .put("branchId", BRANCH.toString())
                        .put("variantId", flow.variant.toString());
        var values = body.putArray("optionItemIds");
        selected.forEach(id -> values.add(id.toString()));
        return body;
    }

    HttpResponse<String> read(List<UUID> selected) throws Exception {
        return service(recipe, PATH, request(selected), RREDENTIAL, TENANT, BRANCH);
    }

    String r(String table) {
        return recipe.schema + "." + table;
    }

    String o(String table) {
        return order.schema + "." + table;
    }

    int count(String table, UUID orderId) {
        return order.root.queryForObject(
                "select count(*) from " + o(table) + " where order_id=?", Integer.class, orderId);
    }

    UUID published(String type, UUID owner, int version, Instant effective, String status) {
        UUID id = UUID.randomUUID();
        var tx =
                new TransactionTemplate(
                        new DataSourceTransactionManager(recipe.root.getDataSource()));
        tx.executeWithoutResult(
                ignored -> {
                    recipe.root.update(
                            "insert into "
                                    + r("recipes")
                                    + "(recipe_id,tenant_id,owner_type,owner_id,version,effective_from,status)"
                                    + " values(?,?,?,?,?,?,?)",
                            id,
                            TENANT,
                            type,
                            owner,
                            version,
                            Timestamp.from(effective),
                            status);
                    recipe.root.update(
                            "insert into "
                                    + r("recipe_lines")
                                    + "(recipe_line_id,tenant_id,recipe_id,ingredient_id,"
                                    + "quantity,unit,waste_pct,stock_unit,conversion_factor)"
                                    + " values(?,?,?,?,1,'g',0,'g',1)",
                            UUID.randomUUID(),
                            TENANT,
                            id,
                            ingredient);
                });
        return id;
    }

    UUID base() {
        return published("PRODUCT_VARIANT", flow.variant, 1, Instant.EPOCH, "ACTIVE");
    }

    void optionGraph() {
        group = UUID.randomUUID();
        normal = UUID.randomUUID();
        topping = UUID.randomUUID();
        catalog.root.update(
                "insert into "
                        + catalog.schema
                        + ".option_groups(id,tenant_id,group_code,group_name,selection_type,max_select)"
                        + " values(?,?,?,'QA','MULTI',2)",
                group,
                TENANT,
                group.toString().substring(0, 20));
        catalog.root.update(
                "insert into "
                        + catalog.schema
                        + ".product_option_groups(id,tenant_id,product_id,option_group_id)"
                        + " values(?,?,?,?)",
                UUID.randomUUID(),
                TENANT,
                flow.product,
                group);
        for (var id : List.of(normal, topping)) {
            catalog.root.update(
                    "insert into "
                            + catalog.schema
                            + ".option_items(id,tenant_id,option_group_id,item_code,item_name,is_topping)"
                            + " values(?,?,?,?,'QA',?)",
                    id,
                    TENANT,
                    group,
                    id.toString().substring(0, 20),
                    id.equals(topping));
        }
    }

    void snapshot(UUID id, String impact, String action) {
        var groups =
                List.of(
                        Map.of(
                                "optionGroupId",
                                group,
                                "selectionType",
                                "MULTI",
                                "minSelect",
                                0,
                                "maxSelect",
                                2,
                                "required",
                                false,
                                "options",
                                List.of(
                                        Map.of("optionItemId", normal, "topping", false),
                                        Map.of("optionItemId", topping, "topping", true))));
        Object replacements =
                action.equals("SET_QUANTITIES")
                        ? List.of(Map.of("ingredientId", ingredient, "quantity", 0, "unit", "g"))
                        : List.of();
        Object rules =
                impact.equals("DISPLAY_ONLY")
                        ? List.of()
                        : List.of(
                                Map.of(
                                        "optionItemId",
                                        normal,
                                        "action",
                                        action,
                                        "replacements",
                                        replacements));
        recipe.root.update(
                "insert into "
                        + r("recipe_option_configurations")
                        + "(recipe_id,tenant_id,configuration) values(?,?,?)",
                id,
                TENANT,
                JSON.writeValueAsString(
                        Map.of(
                                "groups",
                                groups,
                                "policies",
                                List.of(
                                        Map.of(
                                                "optionGroupId",
                                                group,
                                                "impact",
                                                impact,
                                                "options",
                                                rules)))));
    }

    Draft draft(List<UUID> selected, boolean takeaway) throws Exception {
        UUID id;
        if (takeaway) {
            id = UUID.randomUUID();
            data(
                    orderCall(
                            "POST",
                            "",
                            Map.of(
                                    "orderId",
                                    id,
                                    "shiftId",
                                    SHIFT,
                                    "source",
                                    "POS",
                                    "orderType",
                                    "TAKEAWAY"),
                            0,
                            UUID.randomUUID().toString()),
                    201);
        } else {
            id = flow.create();
        }
        var view =
                data(
                                orderCall(
                                        "POST",
                                        "/" + id + "/items",
                                        Map.of(
                                                "variantId",
                                                flow.variant,
                                                "quantity",
                                                1,
                                                "optionItemIds",
                                                selected),
                                        0,
                                        UUID.randomUUID().toString()),
                                200)
                        .path("order");
        return new Draft(
                id,
                UUID.fromString(view.path("items").get(0).path("orderItemId").asText()),
                view.path("version").asInt());
    }

    JsonNode capture(Draft draft) {
        return JSON.readTree(
                order.root.queryForObject(
                        "select recipe_reference_set::text from "
                                + o("order_send_parts")
                                + " where order_id=?",
                        String.class,
                        draft.orderId()));
    }

    ObjectNode event(Draft draft) {
        return (ObjectNode)
                JSON.readTree(
                        order.root.queryForObject(
                                "select payload::text from "
                                        + o("order_outbox")
                                        + " where order_id=? and target='KITCHEN'",
                                String.class,
                                draft.orderId()));
    }

    void delivered(Draft draft) {
        await(
                () ->
                        order.root.queryForObject(
                                        "select count(*) from "
                                                + o("order_outbox")
                                                + " where order_id=? and target='KITCHEN' and"
                                                + " acknowledged_at is not null",
                                        Integer.class,
                                        draft.orderId())
                                == 1,
                20,
                "real durable capture ACK");
        assertThat(
                        kitchen.root.queryForObject(
                                "select count(*) from "
                                        + kitchen.schema
                                        + ".kitchen_tickets where order_id=?",
                                Integer.class,
                                draft.orderId()))
                .isEqualTo(1);
        var stored =
                kitchen.root.queryForObject(
                        "select references_json::text from "
                                + kitchen.schema
                                + ".kitchen_ticket_items where order_item_id=?",
                        String.class,
                        draft.itemId());
        assertThat(JSON.readTree(stored)).isEqualTo(capture(draft));
        assertThat(event(draft).path("parts").get(0).path("references")).isEqualTo(capture(draft));
    }

    void deniedSend(Draft draft, int expected) throws Exception {
        int operations = count("order_operations", draft.orderId()),
                outbox = count("order_outbox", draft.orderId());
        assertThat(flow.send(draft).statusCode()).isEqualTo(expected);
        assertThat(count("order_operations", draft.orderId())).isEqualTo(operations);
        assertThat(count("order_outbox", draft.orderId())).isEqualTo(outbox);
        assertThat(count("order_send_parts", draft.orderId())).isZero();
    }

    void actualIdentities(JsonNode result) {
        for (var reference : result.path("recipes")) {
            var row =
                    recipe.root.queryForMap(
                            "select tenant_id,owner_type,owner_id,version from "
                                    + r("recipes")
                                    + " where recipe_id=?",
                            UUID.fromString(reference.path("recipeId").asText()));
            assertThat(row.get("tenant_id")).isEqualTo(TENANT);
            assertThat(row.get("owner_type")).isEqualTo(reference.path("ownerType").asText());
            assertThat(row.get("owner_id").toString())
                    .isEqualTo(reference.path("ownerId").asText());
            assertThat(row.get("version")).isEqualTo(reference.path("version").asInt());
        }
    }

    @Test
    void recipeLegacyAuthenticationAndCatalogWireBaselineAreDistinct() throws Exception {
        var recipeProfile =
                HttpRequest.newBuilder(
                                URI.create(catalog.base() + "/api/v1/products/" + flow.product))
                        .header("X-Tenant-Id", TENANT.toString())
                        .header("X-Internal-Secret", RoutingProvidersPostgresTest.GATEWAY)
                        .GET()
                        .build();
        var denied = HTTP.send(recipeProfile, HttpResponse.BodyHandlers.ofString());
        assertThat(denied.statusCode()).isEqualTo(401);

        // This fixture exercises the existing public profile only to capture Catalog's real wire
        // response.
        var publicRead =
                HttpRequest.newBuilder(
                                URI.create(catalog.base() + "/api/v1/products/" + flow.product))
                        .header("X-Tenant-Id", TENANT.toString())
                        .header("X-User-Id", UUID.randomUUID().toString())
                        .header("X-User-Role", "KITCHEN")
                        .header("X-Internal-Secret", RoutingProvidersPostgresTest.GATEWAY)
                        .GET()
                        .build();
        var response = HTTP.send(publicRead, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        var body = JSON.readTree(response.body());
        assertThat(body.path("success").asBoolean()).isTrue();
        assertThat(body.path("data").path("productName").isTextual()).isTrue();
        assertThat(body.path("data").has("name")).isFalse();
        assertThat(body.path("data").has("price")).isTrue();
    }

    @Test
    void recipeTenantOnlyCredentialReadsMinimalActualCatalogProjection() throws Exception {
        var response = productReference(TENANT, PRODUCT_REFERENCE_CREDENTIAL);
        assertThat(response.statusCode()).isEqualTo(200);
        var data = JSON.readTree(response.body()).path("data");
        assertThat(data.path("id").asText()).isEqualTo(flow.product.toString());
        assertThat(data.path("productName").asText()).isNotBlank();
        assertThat(data.path("productCode").asText()).isNotBlank();
        assertThat(data.path("unit").asText()).isNotBlank();
        assertThat(data.has("price")).isFalse();
        assertThat(data.has("status")).isFalse();
        assertThat(data.has("tenantId")).isFalse();
        assertThat(data.has("variants")).isFalse();
    }

    @Test
    void recipeProductReferenceRejectsWrongCallerActionAndOtherProviderCredentials()
            throws Exception {
        assertThat(productReference(TENANT, CREDENTIAL).statusCode()).isNotEqualTo(200);
        assertThat(productReference(TENANT, RREDENTIAL).statusCode()).isNotEqualTo(200);

        String wrongCaller = token();
        writeProductReferenceRegistry(
                wrongCaller,
                "order-service",
                "CATALOG_RECIPE_PRODUCT_REFERENCE_READ",
                TENANT,
                true,
                Instant.now().minusSeconds(30),
                Instant.now().plusSeconds(3600),
                Instant.now().plusSeconds(240));
        assertThat(productReference(TENANT, wrongCaller).statusCode()).isEqualTo(403);

        String wrongAction = token();
        writeProductReferenceRegistry(
                wrongAction,
                "recipe-service",
                "CATALOG_SALES_QUOTE",
                TENANT,
                true,
                Instant.now().minusSeconds(30),
                Instant.now().plusSeconds(3600),
                Instant.now().plusSeconds(240));
        assertThat(productReference(TENANT, wrongAction).statusCode()).isEqualTo(403);
    }

    @Test
    void recipeProductReferenceEnforcesTenantScopeAndRejectsIdentityHeaderSpoofing()
            throws Exception {
        assertThat(productReference(UUID.randomUUID(), PRODUCT_REFERENCE_CREDENTIAL).statusCode())
                .isEqualTo(403);
        assertThat(
                        productReference(
                                        TENANT,
                                        PRODUCT_REFERENCE_CREDENTIAL,
                                        "X-Branch-Id",
                                        BRANCH.toString())
                                .statusCode())
                .isEqualTo(401);
        assertThat(
                        productReference(
                                        TENANT,
                                        PRODUCT_REFERENCE_CREDENTIAL,
                                        "X-User-Id",
                                        ACTOR.toString())
                                .statusCode())
                .isEqualTo(401);
        assertThat(
                        productReference(
                                        TENANT,
                                        PRODUCT_REFERENCE_CREDENTIAL,
                                        "X-User-Role",
                                        "OWNER")
                                .statusCode())
                .isEqualTo(401);
        assertThat(
                        productReference(
                                        TENANT,
                                        PRODUCT_REFERENCE_CREDENTIAL,
                                        "X-Tenant-Id",
                                        UUID.randomUUID().toString())
                                .statusCode())
                .isEqualTo(401);
    }

    @Test
    void missingExpiredRevokedAndStaleRecipeProductGrantsFailClosed() throws Exception {
        assertThat(productReference(TENANT, null).statusCode()).isEqualTo(401);
        assertThat(productReference(TENANT, "invalid").statusCode()).isEqualTo(401);

        Instant now = Instant.now();
        writeProductReferenceRegistry(
                PRODUCT_REFERENCE_CREDENTIAL,
                "recipe-service",
                "CATALOG_RECIPE_PRODUCT_REFERENCE_READ",
                TENANT,
                true,
                now.minusSeconds(3600),
                now.minusSeconds(1),
                now.plusSeconds(240));
        assertThat(productReference(TENANT, PRODUCT_REFERENCE_CREDENTIAL).statusCode())
                .isEqualTo(401);

        String rotatedCredential = token();
        var current =
                productReferenceGrant(
                        PRODUCT_REFERENCE_CREDENTIAL,
                        "recipe-service",
                        "CATALOG_RECIPE_PRODUCT_REFERENCE_READ",
                        TENANT,
                        true,
                        now.minusSeconds(30),
                        now.plusSeconds(7200));
        var rotated =
                productReferenceGrant(
                        rotatedCredential,
                        "recipe-service",
                        "CATALOG_RECIPE_PRODUCT_REFERENCE_READ",
                        TENANT,
                        true,
                        now.minusSeconds(30),
                        now.plusSeconds(7200));
        writeProductReferenceRegistry(List.of(current, rotated), now.plusSeconds(240));
        assertThat(productReference(TENANT, PRODUCT_REFERENCE_CREDENTIAL).statusCode())
                .isEqualTo(200);
        assertThat(productReference(TENANT, rotatedCredential).statusCode()).isEqualTo(200);

        var longCurrent =
                productReferenceGrant(
                        PRODUCT_REFERENCE_CREDENTIAL,
                        "recipe-service",
                        "CATALOG_RECIPE_PRODUCT_REFERENCE_READ",
                        TENANT,
                        true,
                        now.minusSeconds(30),
                        now.plusSeconds(172800));
        rotated =
                productReferenceGrant(
                        rotatedCredential,
                        "recipe-service",
                        "CATALOG_RECIPE_PRODUCT_REFERENCE_READ",
                        TENANT,
                        true,
                        now.minusSeconds(30),
                        now.plusSeconds(172800));
        writeProductReferenceRegistry(List.of(longCurrent, rotated), now.plusSeconds(240));
        assertThat(productReference(TENANT, PRODUCT_REFERENCE_CREDENTIAL).statusCode())
                .isEqualTo(503);

        writeProductReferenceRegistry(
                PRODUCT_REFERENCE_CREDENTIAL,
                "recipe-service",
                "CATALOG_RECIPE_PRODUCT_REFERENCE_READ",
                TENANT,
                false,
                now.minusSeconds(30),
                now.plusSeconds(3600),
                now.plusSeconds(240));
        assertThat(productReference(TENANT, PRODUCT_REFERENCE_CREDENTIAL).statusCode())
                .isEqualTo(401);

        writeProductReferenceRegistry(
                PRODUCT_REFERENCE_CREDENTIAL,
                "recipe-service",
                "CATALOG_RECIPE_PRODUCT_REFERENCE_READ",
                TENANT,
                true,
                now.minusSeconds(30),
                now.plusSeconds(3600),
                now.minusSeconds(1));
        assertThat(productReference(TENANT, PRODUCT_REFERENCE_CREDENTIAL).statusCode())
                .isEqualTo(503);
        refresh();
    }

    @Test
    void actualRecipeApplicationMapsRealCatalogEnvelopeThroughServiceTrust() throws Exception {
        UUID rawMaterial = UUID.randomUUID();
        recipe.root.update(
                "insert into "
                        + r("product_recipes")
                        + "(id,tenant_id,selling_product_id,raw_material_id,quantity,unit,conversion_factor)"
                        + " values(?,?,?,?,?,?,?)",
                UUID.randomUUID(),
                TENANT,
                flow.product,
                rawMaterial,
                new BigDecimal("1.000"),
                "g",
                new BigDecimal("1.0000"));
        var request =
                HttpRequest.newBuilder(
                                URI.create(
                                        recipe.base() + "/api/v1/recipes/products/" + flow.product))
                        .timeout(Duration.ofSeconds(10))
                        .header(
                                "Authorization",
                                "Bearer " + recipeStaffBearer(TENANT, BRANCH, "KITCHEN"))
                        .GET()
                        .build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        var data = JSON.readTree(response.body()).path("data");
        var product =
                catalog.root.queryForMap(
                        "select product_code,product_name,unit from "
                                + catalog.schema
                                + ".products where id=?",
                        flow.product);
        assertThat(data.path("productCode").asText())
                .isEqualTo(product.get("product_code").toString());
        assertThat(data.path("productName").asText())
                .isEqualTo(product.get("product_name").toString());
        assertThat(data.path("productUnit").asText()).isEqualTo(product.get("unit").toString());
        assertThat(data.has("price")).isFalse();
        assertThat(data.path("items").isArray()).isTrue();
    }

    @Test
    void actualPublishedRecipeIdentityAndVersion() throws Exception {
        UUID id = base();
        var result = data(read(List.of()), 200);
        assertThat(result.path("recipes").get(0).path("recipeId").asText())
                .isEqualTo(id.toString());
        assertThat(result.path("capture").path("status").asText()).isEqualTo("COMPLETE");
        actualIdentities(result);
    }

    @Test
    void missingBaseProducesIncompleteWithoutFabricatedIdentity() throws Exception {
        var result = data(read(List.of()), 200);
        assertThat(result.path("recipes").size()).isZero();
        assertThat(result.path("capture").path("problems").get(0).path("code").asText())
                .isEqualTo("MISSING_EFFECTIVE_FORMULA");
        assertThat(result.path("capture").path("status").asText()).isEqualTo("INCOMPLETE");
    }

    @Test
    void futureAndInactiveRecipesAreNotEffective() throws Exception {
        published("PRODUCT_VARIANT", flow.variant, 1, Instant.EPOCH, "ARCHIVED");
        published("PRODUCT_VARIANT", flow.variant, 2, Instant.now().plusSeconds(3600), "ACTIVE");
        assertThat(data(read(List.of()), 200).path("recipes").size()).isZero();
    }

    @Test
    void newerEffectiveFromPrecedesLargerOlderVersion() throws Exception {
        optionGraph();
        UUID olderBase = published("PRODUCT_VARIANT", flow.variant, 9, Instant.EPOCH, "ACTIVE");
        UUID newerBase =
                published(
                        "PRODUCT_VARIANT", flow.variant, 2, Instant.EPOCH.plusSeconds(1), "ACTIVE");
        snapshot(olderBase, "DISPLAY_ONLY", "NO_CHANGE");
        snapshot(newerBase, "DISPLAY_ONLY", "NO_CHANGE");
        UUID olderTopping = published("OPTION_ITEM", topping, 9, Instant.EPOCH, "ACTIVE");
        UUID newerTopping =
                published("OPTION_ITEM", topping, 2, Instant.EPOCH.plusSeconds(1), "ACTIVE");

        var result = data(read(List.of(topping)), 200);

        assertThat(result.path("capture").path("status").asText()).isEqualTo("COMPLETE");
        var ids = new ArrayList<String>();
        result.path("recipes")
                .forEach(
                        reference -> {
                            ids.add(reference.path("recipeId").asText());
                            assertThat(reference.path("version").asInt()).isEqualTo(2);
                        });
        assertThat(ids)
                .containsExactlyInAnyOrder(newerBase.toString(), newerTopping.toString())
                .doesNotContain(olderBase.toString(), olderTopping.toString());
        actualIdentities(result);
    }

    @Test
    void sameEffectiveFromSelectsHighestVersion() throws Exception {
        optionGraph();
        Instant effective = Instant.EPOCH;
        UUID lowerBase = published("PRODUCT_VARIANT", flow.variant, 2, effective, "ACTIVE");
        UUID higherBase = published("PRODUCT_VARIANT", flow.variant, 9, effective, "ACTIVE");
        snapshot(lowerBase, "DISPLAY_ONLY", "NO_CHANGE");
        snapshot(higherBase, "DISPLAY_ONLY", "NO_CHANGE");
        UUID lowerTopping = published("OPTION_ITEM", topping, 2, effective, "ACTIVE");
        UUID higherTopping = published("OPTION_ITEM", topping, 9, effective, "ACTIVE");

        var result = data(read(List.of(topping)), 200);

        assertThat(result.path("capture").path("status").asText()).isEqualTo("COMPLETE");
        var ids = new ArrayList<String>();
        result.path("recipes")
                .forEach(
                        reference -> {
                            ids.add(reference.path("recipeId").asText());
                            assertThat(reference.path("version").asInt()).isEqualTo(9);
                        });
        assertThat(ids)
                .containsExactlyInAnyOrder(higherBase.toString(), higherTopping.toString())
                .doesNotContain(lowerBase.toString(), lowerTopping.toString());
        actualIdentities(result);
    }

    @Test
    void missingSelectedToppingRemainsExplicitlyIncomplete() throws Exception {
        optionGraph();
        UUID id = base();
        snapshot(id, "DISPLAY_ONLY", "NO_CHANGE");
        var result = data(read(List.of(topping)), 200);
        actualIdentities(result);
        assertThat(result.path("recipes").size()).isEqualTo(1);
        assertThat(result.path("capture").path("problems").get(0).path("ownerId").asText())
                .isEqualTo(topping.toString());
    }

    @Test
    void displayOnlyNormalOptionNeedsNoIndependentRecipe() throws Exception {
        optionGraph();
        UUID id = base();
        snapshot(id, "DISPLAY_ONLY", "NO_CHANGE");
        var result = data(read(List.of(normal)), 200);
        actualIdentities(result);
        assertThat(result.path("recipes").size()).isEqualTo(1);
        assertThat(result.path("capture").path("status").asText()).isEqualTo("COMPLETE");
    }

    @Test
    void adjustsBaseAndNoChangeUseFrozenOptionConfiguration() throws Exception {
        optionGraph();
        UUID id = base();
        snapshot(id, "ADJUSTS_BASE", "SET_QUANTITIES");
        var first = data(read(List.of(normal)), 200);
        assertThat(first.path("capture").path("status").asText()).isEqualTo("COMPLETE");
        actualIdentities(first);
        UUID next =
                published(
                        "PRODUCT_VARIANT", flow.variant, 2, Instant.EPOCH.plusSeconds(1), "ACTIVE");
        snapshot(next, "ADJUSTS_BASE", "NO_CHANGE");
        var second = data(read(List.of(normal)), 200);
        assertThat(second.path("capture").path("status").asText()).isEqualTo("COMPLETE");
        assertThat(second.path("recipes").get(0).path("version").asInt()).isEqualTo(2);
        actualIdentities(second);
    }

    @Test
    void missingAndNewNormalOptionConfigurationIsNotImplicitNoChange() throws Exception {
        base();
        optionGraph();
        var result = data(read(List.of(normal)), 200);
        assertThat(result.path("capture").path("status").asText()).isEqualTo("INCOMPLETE");
        assertThat(result.path("capture").path("problems").get(0).path("code").asText())
                .isEqualTo("MISSING_OPTION_CONFIGURATION");
    }

    @Test
    void invalidSelectionAndCardinalityNeverBecomeMissingFormula() throws Exception {
        assertThat(read(List.of(UUID.randomUUID())).statusCode()).isEqualTo(400);
        optionGraph();
        assertThat(read(List.of(normal, normal)).statusCode()).isEqualTo(400);
        catalog.root.update(
                "update " + catalog.schema + ".option_groups set max_select=1 where id=?", group);
        assertThat(read(List.of(normal, topping)).statusCode()).isEqualTo(400);
    }

    @Test
    void corruptOwnerAndRecipeMetadataFailsClosed() throws Exception {
        optionGraph();
        UUID id = base();
        recipe.root.update(
                "insert into "
                        + r("recipe_option_configurations")
                        + "(tenant_id,recipe_id,configuration) values(?,?,'broken-json')",
                TENANT,
                id);
        assertThat(read(List.of(normal)).statusCode()).isEqualTo(503);
        recipe.root.update(
                "delete from " + r("recipe_option_configurations") + " where recipe_id=?", id);
        catalog.root.update(
                "update "
                        + catalog.schema
                        + ".option_groups set selection_type='BROKEN' where id=?",
                group);
        code(read(List.of()), 503, "REFERENCE_METADATA_INVALID");
    }

    @Test
    void crossTenantAndBranchCallsHaveNoMutation() throws Exception {
        int before = ownerCalls.get();
        code(
                service(recipe, PATH, request(List.of()), RREDENTIAL, UUID.randomUUID(), BRANCH),
                403,
                "SERVICE_SCOPE_FORBIDDEN");
        code(
                service(recipe, PATH, request(List.of()), RREDENTIAL, TENANT, UUID.randomUUID()),
                403,
                "SERVICE_SCOPE_FORBIDDEN");
        assertThat(ownerCalls.get()).isEqualTo(before);
        var foreign = request(List.of()).put("variantId", UUID.randomUUID().toString());
        assertThat(service(recipe, PATH, foreign, RREDENTIAL, TENANT, BRANCH).statusCode())
                .isEqualTo(404);
    }

    @Test
    void missingAndInvalidCredentialsAreRejected() throws Exception {
        code(
                service(recipe, PATH, request(List.of()), null, TENANT, BRANCH),
                401,
                "SERVICE_AUTH_REQUIRED");
        code(
                service(recipe, PATH, request(List.of()), token(), TENANT, BRANCH),
                401,
                "SERVICE_AUTH_REQUIRED");
        var draft = draft(List.of(), false);
        registry(recipe, List.of(), Instant.now().plusSeconds(290));
        deniedSend(draft, 401);
    }

    @Test
    void wrongServiceAudienceActionAndScopeAreRejected() throws Exception {
        Instant now = Instant.now();
        var wrong =
                grant(
                        RREDENTIAL,
                        recipe.module,
                        List.of("RECIPE_ORDER_REFERENCE_READ"),
                        true,
                        now.minusSeconds(30),
                        now.plusSeconds(600));
        wrong.put("serviceId", "inventory-service");
        registry(recipe, List.of(wrong), now.plusSeconds(290));
        code(read(List.of()), 403, "PURPOSE_FORBIDDEN");
        wrong.put("serviceId", "order-service");
        wrong.put("actions", List.of("UNRELATED"));
        registry(recipe, List.of(wrong), now.plusSeconds(290));
        code(read(List.of()), 403, "PURPOSE_FORBIDDEN");
        wrong.put("audience", "catalog-service");
        registry(recipe, List.of(wrong), now.plusSeconds(290));
        code(read(List.of()), 503, "SERVICE_TRUST_UNAVAILABLE");
    }

    @Test
    void expiredRevokedAndStaleRegistriesFailClosed() throws Exception {
        Instant now = Instant.now();
        registry(
                recipe,
                List.of(
                        grant(
                                RREDENTIAL,
                                recipe.module,
                                List.of("RECIPE_ORDER_REFERENCE_READ"),
                                true,
                                now.minusSeconds(300),
                                now.minusSeconds(1))),
                now.plusSeconds(290));
        code(read(List.of()), 401, "SERVICE_AUTH_REQUIRED");
        registry(
                recipe,
                List.of(
                        grant(
                                RREDENTIAL,
                                recipe.module,
                                List.of("RECIPE_ORDER_REFERENCE_READ"),
                                false,
                                now.minusSeconds(30),
                                now.plusSeconds(600))),
                now.plusSeconds(290));
        code(read(List.of()), 401, "SERVICE_AUTH_REQUIRED");
        registry(recipe, List.of(), now.minusSeconds(1));
        code(read(List.of()), 503, "SERVICE_TRUST_UNAVAILABLE");
    }

    @Test
    void credentialRotationPreservesAuthorityWithoutCrossPurposeReuse() throws Exception {
        String rotated = token();
        Instant now = Instant.now();
        var old =
                grant(
                        RREDENTIAL,
                        recipe.module,
                        List.of("RECIPE_ORDER_REFERENCE_READ"),
                        true,
                        now.minusSeconds(30),
                        now.plusSeconds(600));
        var next =
                grant(
                        rotated,
                        recipe.module,
                        List.of("RECIPE_ORDER_REFERENCE_READ"),
                        true,
                        now.minusSeconds(1),
                        now.plusSeconds(600));
        registry(recipe, List.of(old, next), now.plusSeconds(290));
        data(read(List.of()), 200);
        data(service(recipe, PATH, request(List.of()), rotated, TENANT, BRANCH), 200);
        old.put("enabled", false);
        registry(recipe, List.of(old, next), now.plusSeconds(290));
        code(read(List.of()), 401, "SERVICE_AUTH_REQUIRED");
        data(service(recipe, PATH, request(List.of()), rotated, TENANT, BRANCH), 200);
        assertThat(
                        service(catalog, OWNER_PATH, request(List.of()), rotated, TENANT, BRANCH)
                                .statusCode())
                .isEqualTo(401);
    }

    @Test
    void legacyAndEmployeeProfilesCannotBypassV2() throws Exception {
        code(
                service(
                        recipe,
                        PATH,
                        request(List.of()),
                        RREDENTIAL,
                        TENANT,
                        BRANCH,
                        "X-User-Id",
                        ACTOR.toString()),
                401,
                "SERVICE_AUTH_REQUIRED");
        code(
                service(
                        recipe,
                        PATH,
                        request(List.of()),
                        RREDENTIAL,
                        TENANT,
                        BRANCH,
                        "X-Internal-Secret",
                        LEGACY),
                401,
                "SERVICE_AUTH_REQUIRED");
        code(
                service(
                        recipe,
                        "/internal/recipes/reference-set",
                        request(List.of()),
                        null,
                        TENANT,
                        BRANCH,
                        "X-Internal-Secret",
                        LEGACY),
                410,
                "RECIPE_REFERENCE_PROFILE_RETIRED");
        assertThat(
                        service(
                                        catalog,
                                        "/internal/catalog/v2/sales-quote",
                                        flow.quoteRequest(),
                                        OWNER_CREDENTIAL,
                                        TENANT,
                                        BRANCH)
                                .statusCode())
                .isEqualTo(403);
    }

    @Test
    void providerOutageAndTimeoutNeverBecomeIncompleteSuccess() throws Exception {
        var draft = draft(List.of(), false);
        ownerMode.set("DOWN");
        deniedSend(draft, 503);
        ownerMode.set("TIMEOUT");
        try {
            deniedSend(draft, 503);
        } finally {
            timeoutRelease.countDown();
            ownerMode.set("PASS");
        }
    }

    @Test
    void tamperedCorrelationAndScopeResponsesAreRejected() throws Exception {
        var draft = draft(List.of(), false);
        ownerMode.set("CORRELATION");
        deniedSend(draft, 503);
        ownerMode.set("PASS");
        referenceMode.set("CORRELATION");
        deniedSend(draft, 503);
        var mismatch = request(List.of()).put("branchId", UUID.randomUUID().toString());
        code(
                service(recipe, PATH, mismatch, RREDENTIAL, TENANT, BRANCH),
                403,
                "SERVICE_SCOPE_FORBIDDEN");
    }

    @Test
    void completeCaptureMatchesCommittedPartOutboxAndKitchen() throws Exception {
        base();
        var draft = draft(List.of(), false);
        var response = data(flow.send(draft), 202);
        assertThat(response.toString()).contains("capture", "COMPLETE");
        delivered(draft);
        actualIdentities(capture(draft));
        assertThat(capture(draft).path("capture").path("status").asText()).isEqualTo("COMPLETE");
    }

    @Test
    void incompleteSaleStoresWarningsAndNoInventedReferences() throws Exception {
        var draft = draft(List.of(), false);
        data(flow.send(draft), 202);
        delivered(draft);
        assertThat(capture(draft).path("recipes").size()).isZero();
        assertThat(capture(draft).path("capture").path("status").asText()).isEqualTo("INCOMPLETE");
        assertThat(capture(draft).path("capture").path("problems").get(0).path("code").asText())
                .isEqualTo("MISSING_EFFECTIVE_FORMULA");
    }

    @Test
    void committedReplayNeverResolvesLatestRecipe() throws Exception {
        base();
        replay(false);
    }

    @Test
    void incompleteReplayStaysIncompleteAfterPublication() throws Exception {
        replay(true);
    }

    void replay(boolean incomplete) throws Exception {
        var draft = draft(List.of(), false);
        String key = UUID.randomUUID().toString();
        var input = Map.of("orderItemIds", List.of(draft.itemId()));
        var original =
                data(
                        orderCall(
                                "POST",
                                "/" + draft.orderId() + "/send-to-kitchen",
                                input,
                                draft.version(),
                                key),
                        202);
        var before = capture(draft);
        String payload = event(draft).toString();
        published(
                "PRODUCT_VARIANT",
                flow.variant,
                incomplete ? 1 : 2,
                Instant.now().minusSeconds(1),
                "ACTIVE");
        int calls = referenceCalls.get();
        ownerMode.set("DOWN");
        var repeated =
                data(
                        orderCall(
                                "POST",
                                "/" + draft.orderId() + "/send-to-kitchen",
                                input,
                                draft.version(),
                                key),
                        202);
        assertThat(repeated).isEqualTo(original);
        assertThat(referenceCalls.get()).isEqualTo(calls);
        assertThat(capture(draft)).isEqualTo(before);
        assertThat(event(draft).toString()).isEqualTo(payload);
        if (incomplete) {
            assertThat(before.path("capture").path("status").asText()).isEqualTo("INCOMPLETE");
        }
    }

    @Test
    void lostKitchenAckRetriesOriginalCapturedPayload() throws Exception {
        base();
        var draft = draft(List.of(), false);
        RoutingProvidersPostgresTest.deliveryMode.set("LOST_ACK");
        data(flow.send(draft), 202);
        delivered(draft);
        assertThat(
                        order.root.queryForObject(
                                "select attempts from "
                                        + o("order_outbox")
                                        + " where order_id=? and target='KITCHEN'",
                                Integer.class,
                                draft.orderId()))
                .isEqualTo(2);
    }

    @Test
    void takeawayUsesSameCaptureAndDurableAckSemantics() throws Exception {
        base();
        var draft = draft(List.of(), true);
        data(flow.send(draft), 202);
        delivered(draft);
        assertThat(event(draft).path("orderType").asText()).isEqualTo("TAKEAWAY");
        actualIdentities(capture(draft));
    }

    @Test
    void orderCommitRollbackLeavesNoPartialReferencesOrEvents() throws Exception {
        base();
        var draft = draft(List.of(), false);
        order.root.execute("revoke insert on " + o("order_send_parts") + " from " + order.role);
        try {
            assertThat(flow.send(draft).statusCode()).isGreaterThanOrEqualTo(400);
        } finally {
            order.root.execute("grant insert on " + o("order_send_parts") + " to " + order.role);
        }
        assertThat(count("order_send_parts", draft.orderId())).isZero();
        assertThat(count("order_send_batches", draft.orderId())).isZero();
        assertThat(
                        order.root.queryForObject(
                                "select version from " + o("orders") + " where order_id=?",
                                Integer.class,
                                draft.orderId()))
                .isEqualTo(draft.version());
        assertThat(
                        order.root.queryForObject(
                                "select count(*) from "
                                        + o("order_outbox")
                                        + " where order_id=? and target='KITCHEN'",
                                Integer.class,
                                draft.orderId()))
                .isZero();
    }

    @Test
    void legacyHistoryAndStoredReplayRemainUnchanged() throws Exception {
        base();
        var source = draft(List.of(), false);
        data(flow.send(source), 202);
        delivered(source);
        var historical = draft(List.of(), false);
        UUID batch = UUID.randomUUID(), part = UUID.randomUUID(), ticket = UUID.randomUUID();
        var legacyRefs = (ObjectNode) capture(source);
        legacyRefs.remove("capture");
        var transaction =
                new TransactionTemplate(
                        new DataSourceTransactionManager(order.root.getDataSource()));
        // Insert a separate old-shaped fixture; never update/delete a committed send record.
        transaction.executeWithoutResult(
                ignored -> {
                    order.root.execute("set local search_path to " + order.schema);
                    order.root.update(
                            "update "
                                    + o("order_items")
                                    + " set status='QUEUED' where order_item_id=?",
                            historical.itemId());
                    order.root.update(
                            "update " + o("orders") + " set status='PENDING' where order_id=?",
                            historical.orderId());
                    order.root.update(
                            "insert into "
                                    + o("order_send_batches")
                                    + " select"
                                    + " ?,tenant_id,branch_id,?,committed_at,replace(financial_snapshot::text,?,?)::jsonb"
                                    + " from "
                                    + o("order_send_batches")
                                    + " where order_id=?",
                            batch,
                            historical.orderId(),
                            source.itemId().toString(),
                            historical.itemId().toString(),
                            source.orderId());
                    order.root.update(
                            "insert into "
                                    + o("order_send_parts")
                                    + " select ?,tenant_id,branch_id,?,?,?,"
                                    + " ?,prep_area_id,quantity,?::jsonb from "
                                    + o("order_send_parts")
                                    + " where order_id=?",
                            part,
                            historical.orderId(),
                            batch,
                            historical.itemId(),
                            ticket,
                            JSON.writeValueAsString(legacyRefs),
                            source.orderId());
                });
        var view = data(orderCall("GET", "/" + historical.orderId(), null, 0, "read"), 200);
        var storedResult = JSON.valueToTree(Map.of("order", view, "operationId", batch));
        var input = Map.of("orderItemIds", List.of(historical.itemId()));
        String key = UUID.randomUUID().toString();
        String hash =
                RoutingProvidersPostgresTest.digest(
                        "SEND:" + historical.orderId() + "\n" + JSON.writeValueAsString(input));
        var oldEvent =
                event(source)
                        .deepCopy()
                        .put("orderId", historical.orderId().toString())
                        .put("batchId", batch.toString())
                        .put("ticketId", ticket.toString())
                        .put("eventId", ticket.toString());
        var oldPart = (ObjectNode) oldEvent.path("parts").get(0);
        oldPart.put("partId", part.toString())
                .put("orderItemId", historical.itemId().toString())
                .put("ticketId", ticket.toString());
        oldPart.set("references", legacyRefs);
        ((ObjectNode) oldEvent.path("items").get(0))
                .put("orderItemId", historical.itemId().toString());
        order.root.update(
                "insert into "
                        + o("order_operations")
                        + " values(?,?,?,?,?,?::jsonb,current_timestamp)",
                TENANT,
                BRANCH,
                key,
                hash,
                historical.orderId(),
                JSON.writeValueAsString(storedResult));
        order.root.update(
                "insert into "
                        + o("order_outbox")
                        + "(event_id,tenant_id,branch_id,order_id,operation_id,"
                        + "target,payload,actor_id,actor_role,created_at,acknowledged_at)"
                        + " values(?,?,?,?,?,'KITCHEN',?::jsonb,?,'CASHIER',current_timestamp,current_timestamp)",
                ticket,
                TENANT,
                BRANCH,
                historical.orderId(),
                batch,
                JSON.writeValueAsString(oldEvent),
                ACTOR);
        String history =
                order.root.queryForObject(
                        "select recipe_reference_set::text from "
                                + o("order_send_parts")
                                + " where order_id=?",
                        String.class,
                        historical.orderId());
        String response =
                order.root.queryForObject(
                        "select response::text from "
                                + o("order_operations")
                                + " where idempotency_key=?",
                        String.class,
                        key);
        String payload = event(historical).toString();
        int calls = referenceCalls.get();
        ownerMode.set("DOWN");
        var repeated =
                data(
                        orderCall(
                                "POST",
                                "/" + historical.orderId() + "/send-to-kitchen",
                                input,
                                historical.version(),
                                key),
                        202);
        assertThat(repeated).isEqualTo(storedResult);
        assertThat(referenceCalls.get()).isEqualTo(calls);
        assertThat(repeated.toString()).doesNotContain("\"capture\"");
        assertThat(
                        order.root.queryForObject(
                                "select response::text from "
                                        + o("order_operations")
                                        + " where idempotency_key=?",
                                String.class,
                                key))
                .isEqualTo(response);
        assertThat(
                        order.root.queryForObject(
                                "select recipe_reference_set::text from "
                                        + o("order_send_parts")
                                        + " where order_id=?",
                                String.class,
                                historical.orderId()))
                .isEqualTo(history);
        assertThat(event(historical).toString()).isEqualTo(payload);
    }

    @Test
    void changedCaptureWithSameEventIdentityConflicts() throws Exception {
        base();
        var draft = draft(List.of(), false);
        data(flow.send(draft), 202);
        delivered(draft);
        var changed = event(draft);
        ((ObjectNode) changed.path("parts").get(0).path("references").path("capture"))
                .put("resolvedAt", Instant.EPOCH.toString());
        code(
                service(kitchen, "/internal/kitchen/receive", changed, KREDENTIAL, TENANT, BRANCH),
                409,
                "EVENT_CONTENT_CONFLICT");
        delivered(draft);
    }

    @Test
    void recipeRlsScopesUnfilteredSqlOnReusedConnection() {
        var id = base();
        var tx =
                new TransactionTemplate(
                        new DataSourceTransactionManager(recipe.root.getDataSource()));
        tx.executeWithoutResult(
                status -> {
                    recipe.root.execute("set local role " + recipe.role);
                    var query = "select count(*) from " + r("recipes") + " where recipe_id=?";
                    for (String scope :
                            List.of("", TENANT.toString(), UUID.randomUUID().toString(), "")) {
                        recipe.root.queryForObject(
                                "select set_config('app.tenant_id', ?, true)", String.class, scope);
                        assertThat(recipe.root.queryForObject(query, Long.class, id))
                                .isEqualTo(TENANT.toString().equals(scope) ? 1L : 0L);
                    }
                });
    }

    @Test
    void concurrentPublicationDoesNotMixRecipeSnapshotVersions() throws Exception {
        base();
        // A fixture-only policy makes actual connection isolation/read-only properties observable.
        recipe.root.execute(
                "create policy reference_snapshot on "
                        + r("recipes")
                        + " as restrictive using"
                        + " (current_setting('transaction_isolation')='repeatable read' and"
                        + " current_setting('transaction_read_only')='on')");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var ready = new CountDownLatch(1);
            var publish =
                    pool.submit(
                            () -> {
                                ready.await();
                                return published(
                                        "PRODUCT_VARIANT",
                                        flow.variant,
                                        2,
                                        Instant.EPOCH.plusSeconds(1),
                                        "ACTIVE");
                            });
            var reads = new ArrayList<Future<HttpResponse<String>>>();
            for (int i = 0; i < 4; i++) {
                reads.add(
                        pool.submit(
                                () -> {
                                    ready.await();
                                    return read(List.of());
                                }));
            }
            ready.countDown();
            publish.get();
            for (var response : reads) {
                var result = data(response.get(), 200);
                assertThat(result.path("capture").path("status").asText()).isEqualTo("COMPLETE");
                actualIdentities(result);
            }
        } finally {
            recipe.root.execute("drop policy reference_snapshot on " + r("recipes"));
        }
    }

    @Test
    void referenceReadsNeverWriteStockOrFinancialState() throws Exception {
        base();
        long payments =
                order.root.queryForObject(
                        "select count(*) from " + o("order_payments"), Long.class);
        long rows = recipe.root.queryForObject("select count(*) from " + r("recipes"), Long.class);
        for (int i = 0; i < 3; i++) {
            actualIdentities(data(read(List.of()), 200));
        }
        assertThat(recipe.root.queryForObject("select count(*) from " + r("recipes"), Long.class))
                .isEqualTo(rows);
        assertThat(
                        order.root.queryForObject(
                                "select count(*) from " + o("order_payments"), Long.class))
                .isEqualTo(payments);
        assertThat(
                        recipe.root.queryForObject(
                                "select count(*) from pg_tables where schemaname=? and (tablename"
                                    + " like '%stock%' or tablename like '%ledger%' or tablename"
                                    + " like '%binding%')",
                                Integer.class, recipe.schema))
                .isZero();
    }
}
