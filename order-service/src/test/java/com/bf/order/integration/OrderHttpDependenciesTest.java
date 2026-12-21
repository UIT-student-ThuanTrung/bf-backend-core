package com.bf.order.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.TakeawayPolicy;
import com.bf.order.security.OrderDownstreamHeaders;
import com.bf.order.security.OrderScope;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

class OrderHttpDependenciesTest {
    @Test
    void recipeV2RequiresCorrelatedCompleteOrExplicitIncompleteMetadata() throws Exception {
        var tamper = new AtomicReference<>("");
        UUID variant = UUID.randomUUID();
        server.createContext(
                "/refs-v2",
                exchange -> {
                    var request = json.readTree(exchange.getRequestBody().readAllBytes());
                    receivedHeaders.set(Map.copyOf(exchange.getRequestHeaders()));
                    var capture =
                            json.createObjectNode()
                                    .put("schemaVersion", 2)
                                    .put("requestId", request.path("requestId").asText())
                                    .put("tenantId", scope.tenantId().toString())
                                    .put("branchId", scope.branchId().toString())
                                    .put("variantId", variant.toString())
                                    .put("resolvedAt", Instant.now().toString())
                                    .put("status", "INCOMPLETE");
                    capture.putArray("selectedOptionItemIds");
                    capture.putArray("toppingOptionItemIds");
                    capture.putArray("problems")
                            .addObject()
                            .put("code", "MISSING_EFFECTIVE_FORMULA")
                            .put("ownerType", "PRODUCT_VARIANT")
                            .put("ownerId", variant.toString());
                    if (tamper.get().equals("correlation")) {
                        capture.put("requestId", UUID.randomUUID().toString());
                    }
                    if (tamper.get().equals("scope")) {
                        capture.put("branchId", UUID.randomUUID().toString());
                    }
                    if (tamper.get().equals("coverage")) {
                        capture.put("status", "COMPLETE");
                    }
                    var data = json.createObjectNode();
                    data.putArray("recipes");
                    data.set("capture", capture);
                    if (tamper.get().equals("legacy")) {
                        data.remove("capture");
                    }
                    byte[] body = json.writeValueAsBytes(Map.of("success", true, "data", data));
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/refs-v2";
        env.withProperty("order.dependencies.recipe.reference-set-v2-url", endpoint)
                .withProperty("order.dependencies.recipe.service-credential", "R".repeat(43));
        var quote =
                new Order.Quote(
                        variant,
                        BigDecimal.TEN,
                        BigDecimal.valueOf(8),
                        UUID.randomUUID(),
                        "qa",
                        Instant.now(),
                        List.of());
        var item =
                new Order.Item(
                        UUID.randomUUID(),
                        quote,
                        1,
                        null,
                        Order.Progress.DRAFT,
                        scope.userId(),
                        Instant.now());
        var result = OrderScopeContext.call(scope, () -> client.references(item));
        assertThat(result.verificationStatus()).isEqualTo("INCOMPLETE");
        assertThat(result.recipes()).isEmpty();
        assertThat(receivedHeaders.get().keySet())
                .noneMatch(
                        key ->
                                key.equalsIgnoreCase("X-User-Id")
                                        || key.equalsIgnoreCase("X-Internal-Secret"));
        for (String mode : List.of("correlation", "scope", "coverage", "legacy")) {
            tamper.set(mode);
            assertThatThrownBy(() -> OrderScopeContext.call(scope, () -> client.references(item)))
                    .isInstanceOf(OrderFailure.class);
        }
        env.withProperty("order.dependencies.recipe.reference-set-v2-url", "");
        assertThatThrownBy(() -> OrderScopeContext.call(scope, () -> client.references(item)))
                .hasMessage("DEPENDENCY_NOT_CONFIGURED");
    }

    @Test
    void serviceModeForbidsHttpOutsideQaAndNeverUsesLegacyCredential() {
        env.withProperty("order.dependencies.kitchen.receive-url", url)
                .withProperty("order.dependencies.kitchen.secret", "legacy-only");
        String payload = json.writeValueAsString(Map.of("eventId", UUID.randomUUID()));
        assertThatThrownBy(
                        () ->
                                OrderScopeContext.call(
                                        scope,
                                        () -> {
                                            client.deliver("KITCHEN", payload);
                                            return null;
                                        }))
                .hasMessage("DEPENDENCY_NOT_CONFIGURED");
        env.withProperty("order.dependencies.kitchen.service-credential", "Q".repeat(43))
                .withProperty("bf.service-trust.allow-loopback-http", "false");
        assertThatThrownBy(
                        () ->
                                OrderScopeContext.call(
                                        scope,
                                        () -> {
                                            client.deliver("KITCHEN", payload);
                                            return null;
                                        }))
                .hasMessage("DEPENDENCY_CONFIGURATION_INVALID");
        assertThat(calls).hasValue(0);
    }

    @Test
    void quoteCorrelatesBothProvidersAndRejectsTamperedResponses() {
        UUID variant = UUID.randomUUID(),
                product = UUID.randomUUID(),
                category = UUID.randomUUID(),
                station = UUID.randomUUID();
        var tamper = new AtomicReference<>("");
        server.createContext(
                "/catalog-v2",
                exchange -> {
                    var request =
                            json.readTree(
                                    new String(
                                            exchange.getRequestBody().readAllBytes(),
                                            StandardCharsets.UTF_8));
                    var facts =
                            json.createObjectNode()
                                    .put("schemaVersion", 2)
                                    .put("requestId", request.path("requestId").asText())
                                    .put("tenantId", scope.tenantId().toString())
                                    .put("branchId", scope.branchId().toString())
                                    .put("productId", product.toString())
                                    .put("categoryId", category.toString())
                                    .put("variantId", variant.toString())
                                    .put("unitPriceSnapshot", 10)
                                    .put("vatRate", 8)
                                    .put("revision", "qa")
                                    .put("verifiedAt", Instant.EPOCH.toString());
                    if (!tamper.get().equals("legacy")) {
                        facts.put("productName", "Cà phê sữa đá").put("variantName", "L");
                    }
                    facts.putArray("options");
                    if (tamper.get().equals("catalog-nonce")) {
                        facts.put("requestId", UUID.randomUUID().toString());
                    }
                    if (tamper.get().equals("catalog-scope")) {
                        facts.put("tenantId", UUID.randomUUID().toString());
                    }
                    if (tamper.get().equals("catalog-variant")) {
                        facts.put("variantId", UUID.randomUUID().toString());
                    }
                    byte[] bytes = json.writeValueAsBytes(Map.of("success", true, "data", facts));
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
        server.createContext(
                "/kitchen-v2",
                exchange -> {
                    receivedHeaders.set(Map.copyOf(exchange.getRequestHeaders()));
                    var request =
                            json.readTree(
                                    new String(
                                            exchange.getRequestBody().readAllBytes(),
                                            StandardCharsets.UTF_8));
                    var result = (ObjectNode) request.deepCopy();
                    var routed = (ObjectNode) result.path("items").get(0);
                    routed.put("prepAreaId", station.toString()).put("matchedBy", "PRODUCT");
                    if (tamper.get().equals("kitchen-key")) {
                        routed.put("itemKey", UUID.randomUUID().toString());
                    }
                    if (tamper.get().equals("kitchen-product")) {
                        routed.put("productId", UUID.randomUUID().toString());
                    }
                    if (tamper.get().equals("kitchen-category")) {
                        routed.put("categoryId", UUID.randomUUID().toString());
                    }
                    byte[] bytes = json.writeValueAsBytes(Map.of("success", true, "data", result));
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        env.withProperty("order.dependencies.catalog.sales-quote-v2-url", base + "/catalog-v2")
                .withProperty("order.dependencies.catalog.service-credential", "C".repeat(43))
                .withProperty("order.dependencies.kitchen.route-items-v2-url", base + "/kitchen-v2")
                .withProperty("order.dependencies.kitchen.service-credential", "K".repeat(43));
        var input = new ItemInput(variant, 1, List.of(), null);
        var quote = OrderScopeContext.call(scope, () -> client.quote(input));
        assertThat(quote.prepAreaId()).isEqualTo(station);
        assertThat(quote.productId()).isEqualTo(product);
        assertThat(quote.categoryId()).isEqualTo(category);
        assertThat(quote.productName()).isEqualTo("Cà phê sữa đá");
        assertThat(quote.variantName()).isEqualTo("L");
        tamper.set("legacy");
        var legacy = OrderScopeContext.call(scope, () -> client.quote(input));
        assertThat(legacy.productName()).isNull();
        assertThat(legacy.unitPriceSnapshot()).isEqualByComparingTo(quote.unitPriceSnapshot());
        assertThat(receivedHeaders.get().keySet())
                .noneMatch(
                        key ->
                                key.equalsIgnoreCase("X-User-Id")
                                        || key.equalsIgnoreCase("X-User-Role")
                                        || key.equalsIgnoreCase("X-Internal-Secret"));
        for (String mode :
                List.of(
                        "catalog-nonce",
                        "catalog-scope",
                        "catalog-variant",
                        "kitchen-key",
                        "kitchen-product",
                        "kitchen-category")) {
            tamper.set(mode);
            assertThatThrownBy(() -> OrderScopeContext.call(scope, () -> client.quote(input)))
                    .hasMessage(
                            mode.startsWith("catalog")
                                    ? "INVALID_CATALOG_QUOTE"
                                    : "INVALID_KITCHEN_ROUTE");
        }
    }

    HttpServer server;
    final MockEnvironment env =
            new MockEnvironment()
                    .withProperty("bf.service-trust.allow-loopback-http", "true")
                    .withProperty("bf.service-trust.environment", "isolated-qa")
                    .withProperty(
                            "bf.service-trust.qa-run-id",
                            UUID.randomUUID().toString().replace("-", ""));
    final JsonMapper json = JsonMapper.builder().findAndAddModules().build();
    final OrderScope scope =
            new OrderScope(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    OrderScope.Role.WAITER);
    final AtomicReference<String> response = new AtomicReference<>();
    final AtomicInteger calls = new AtomicInteger();
    final AtomicReference<Map<String, List<String>>> receivedHeaders = new AtomicReference<>();
    final AtomicReference<String> receivedBody = new AtomicReference<>();
    OrderHttpDependencies client;
    String url;

    @BeforeEach
    void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/owner",
                exchange -> {
                    calls.incrementAndGet();
                    receivedHeaders.set(Map.copyOf(exchange.getRequestHeaders()));
                    receivedBody.set(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
                    byte[] bytes = response.get().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(202, bytes.length);
                    try (var stream = exchange.getResponseBody()) {
                        stream.write(bytes);
                    }
                });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/owner";
        client =
                new OrderHttpDependencies(
                        env, new OrderDownstreamHeaders("qa-gateway"), json, 1000);
    }

    @AfterEach
    void close() {
        client.close();
        server.stop(0);
        OrderScopeContext.clear();
    }

    @Test
    void tableAndKitchenLegacyOperationsUseServiceHeadersWithoutChangingAuditPayload() {
        UUID table = UUID.randomUUID();
        env.withProperty("order.dependencies.table.verify-table-url", url)
                .withProperty("order.dependencies.table.receive-url", url)
                .withProperty("order.dependencies.table.secret", "qa-table-only");
        response.set(
                json.writeValueAsString(
                        Map.of(
                                "success",
                                true,
                                "data",
                                Map.of(
                                        "tableId",
                                        table,
                                        "tenantId",
                                        scope.tenantId(),
                                        "branchId",
                                        scope.branchId(),
                                        "active",
                                        true,
                                        "status",
                                        "AVAILABLE"))));
        OrderScopeContext.call(
                scope,
                () -> {
                    client.verifyTable(table);
                    return null;
                });
        assertServiceHeaders("qa-table-only");

        UUID event = UUID.randomUUID();
        response.set(
                json.writeValueAsString(
                        Map.of(
                                "success",
                                true,
                                "data",
                                Map.of("eventId", event, "durable", true))));
        String tablePayload =
                json.writeValueAsString(
                        Map.of(
                                "eventId",
                                event,
                                "orderId",
                                UUID.randomUUID(),
                                "createdBy",
                                scope.userId()));
        OrderScopeContext.call(
                scope,
                () -> {
                    client.deliver("TABLE", tablePayload);
                    return null;
                });
        assertServiceHeaders("qa-table-only");
        assertThat(json.readTree(receivedBody.get())).isEqualTo(json.readTree(tablePayload));

        env.withProperty("order.dependencies.kitchen.secret", "qa-kitchen-only");
        for (var operation :
                Map.of(
                                "ITEM_CANCELLED",
                                "cancel-item",
                                "ITEM_MODIFIED",
                                "modify-item",
                                "TABLE_MOVED",
                                "move-table")
                        .entrySet()) {
            env.withProperty("order.dependencies.kitchen." + operation.getValue() + "-url", url);
            String payload =
                    json.writeValueAsString(
                            Map.of(
                                    "eventId",
                                    event,
                                    "action",
                                    operation.getKey(),
                                    "orderId",
                                    UUID.randomUUID(),
                                    "createdBy",
                                    scope.userId()));
            OrderScopeContext.call(
                    scope,
                    () -> {
                        client.deliver("KITCHEN", payload);
                        return null;
                    });
            assertServiceHeaders("qa-kitchen-only");
            assertThat(json.readTree(receivedBody.get())).isEqualTo(json.readTree(payload));
        }
    }

    private void assertServiceHeaders(String expected) {
        var outgoing = receivedHeaders.get();
        assertThat(outgoing.get("X-internal-secret")).containsExactly(expected);
        assertThat(outgoing.get("X-tenant-id")).containsExactly(scope.tenantId().toString());
        assertThat(outgoing.get("X-branch-id")).containsExactly(scope.branchId().toString());
        assertThat(outgoing.keySet())
                .noneMatch(
                        name ->
                                List.of("x-user-id", "x-user-role", "authorization", "cookie")
                                        .contains(name.toLowerCase(Locale.ROOT)));
    }

    @Test
    void legacyUpdatesRequireMatchingDurableAckAndDistinctCredential() {
        UUID event = UUID.randomUUID();
        for (String action : List.of("TABLE", "ITEM_CANCELLED", "ITEM_MODIFIED", "TABLE_MOVED")) {
            boolean table = "TABLE".equals(action);
            String owner = table ? "table" : "kitchen";
            String target = table ? "TABLE" : "KITCHEN";
            String operation = switch (action) {
                case "ITEM_CANCELLED" -> "cancel-item";
                case "ITEM_MODIFIED" -> "modify-item";
                case "TABLE_MOVED" -> "move-table";
                default -> "receive";
            };
            env.withProperty("order.dependencies." + owner + "." + operation + "-url", url)
                    .withProperty(
                            "order.dependencies." + owner + ".secret", "qa-legacy-owner-only");
            String payload =
                    json.writeValueAsString(
                            table
                                    ? Map.of("eventId", event)
                                    : Map.of("eventId", event, "action", action));
            for (var ack :
                    List.of(
                            Map.of("eventId", event, "durable", false),
                            Map.of("eventId", UUID.randomUUID(), "durable", true))) {
                response.set(json.writeValueAsString(Map.of("success", true, "data", ack)));
                assertThatThrownBy(
                                () ->
                                        OrderScopeContext.call(
                                                scope,
                                                () -> {
                                                    client.deliver(target, payload);
                                                    return null;
                                                }))
                        .hasMessage("DURABLE_ACK_REQUIRED");
            }
        }
        int before = calls.get();
        env.withProperty("order.dependencies.table.secret", "qa-gateway");
        assertThatThrownBy(
                        () ->
                                OrderScopeContext.call(
                                        scope,
                                        () -> {
                                            client.deliver(
                                                    "TABLE",
                                                    json.writeValueAsString(
                                                            Map.of("eventId", event)));
                                            return null;
                                        }))
                .hasMessage("DEPENDENCY_CONFIGURATION_INVALID");
        assertThat(calls).hasValue(before);
    }

    @Test
    void noConfigurationFailsClosedWithoutAnyOwnerCall() {
        assertThatThrownBy(
                        () ->
                                OrderScopeContext.call(
                                        scope, () -> client.verifyShift(UUID.randomUUID())))
                .isInstanceOf(OrderFailure.class)
                .hasMessage("DEPENDENCY_NOT_CONFIGURED");
        assertThat(calls).hasValue(0);
    }

    @Test
    void verifiesRealResponseAndForwardsOnlyScopedAllowlist() {
        UUID shift = UUID.randomUUID();
        env.withProperty("order.dependencies.cashflow.verify-shift-url", url)
                .withProperty("order.dependencies.cashflow.secret", "qa-cashflow-only");
        response.set(
                json.writeValueAsString(
                        Map.of(
                                "success",
                                true,
                                "data",
                                Map.of(
                                        "shiftId",
                                        shift,
                                        "tenantId",
                                        scope.tenantId(),
                                        "branchId",
                                        scope.branchId(),
                                        "status",
                                        "OPEN",
                                        "openedBy",
                                        UUID.randomUUID(),
                                        "openedAt",
                                        "2026-11-21T01:00:00Z",
                                        "initialBalance",
                                        0))));
        var result = OrderScopeContext.call(scope, () -> client.verifyShift(shift));
        assertThat(result.shiftId()).isEqualTo(shift);
        assertThat(calls).hasValue(1);
        var headers = receivedHeaders.get();
        assertThat(headers.get("X-internal-secret")).containsExactly("qa-cashflow-only");
        assertThat(headers.get("X-tenant-id")).containsExactly(scope.tenantId().toString());
        assertThat(headers.keySet())
                .noneMatch(
                        k ->
                                k.equalsIgnoreCase("Authorization")
                                        || k.equalsIgnoreCase("Cookie")
                                        || k.equalsIgnoreCase("X-User-Role")
                                        || k.equalsIgnoreCase("X-User-Id"));
    }

    @Test
    void http202WithoutMatchingDurableAckDoesNotCompleteDelivery() {
        UUID event = UUID.randomUUID();
        env.withProperty("order.dependencies.kitchen.receive-url", url)
                .withProperty("order.dependencies.kitchen.service-credential", "Q".repeat(43));
        response.set(
                json.writeValueAsString(
                        Map.of(
                                "success",
                                true,
                                "data",
                                Map.of("eventId", event, "durable", false))));
        String payload = json.writeValueAsString(Map.of("eventId", event));
        assertThatThrownBy(
                        () ->
                                OrderScopeContext.call(
                                        scope,
                                        () -> {
                                            client.deliver("KITCHEN", payload);
                                            return null;
                                        }))
                .hasMessage("DURABLE_ACK_REQUIRED");
        response.set(
                json.writeValueAsString(
                        Map.of(
                                "success",
                                true,
                                "data",
                                Map.of("eventId", UUID.randomUUID(), "durable", true))));
        assertThatThrownBy(
                        () ->
                                OrderScopeContext.call(
                                        scope,
                                        () -> {
                                            client.deliver("KITCHEN", payload);
                                            return null;
                                        }))
                .hasMessage("DURABLE_ACK_REQUIRED");
        response.set(
                json.writeValueAsString(
                        Map.of(
                                "success",
                                true,
                                "data",
                                Map.of("eventId", event, "durable", true))));
        assertThatCode(
                        () ->
                                OrderScopeContext.call(
                                        scope,
                                        () -> {
                                            client.deliver("KITCHEN", payload);
                                            return null;
                                        }))
                .doesNotThrowAnyException();
    }

    @Test
    void refusesGatewayCredentialAndUnsafeEndpointConfiguration() {
        env.withProperty("order.dependencies.cashflow.verify-shift-url", url)
                .withProperty("order.dependencies.cashflow.secret", "qa-gateway");
        assertThatThrownBy(
                        () ->
                                OrderScopeContext.call(
                                        scope, () -> client.verifyShift(UUID.randomUUID())))
                .hasMessage("DEPENDENCY_CONFIGURATION_INVALID");
        env.withProperty("order.dependencies.cashflow.verify-shift-url", "file:///tmp/invalid");
        assertThatThrownBy(
                        () ->
                                OrderScopeContext.call(
                                        scope, () -> client.verifyShift(UUID.randomUUID())))
                .hasMessage("DEPENDENCY_CONFIGURATION_INVALID");
        assertThat(calls).hasValue(0);
    }

    @Test
    void invalidEnvelopeDoesNotBecomeSuccessfulAuthority() {
        env.withProperty("order.dependencies.cashflow.verify-shift-url", url)
                .withProperty("order.dependencies.cashflow.secret", "qa-cashflow-only");
        for (String body :
                List.of(
                        "{}",
                        "{\"success\":true,\"data\":null}",
                        "{\"success\":false,\"data\":{}}")) {
            response.set(body);
            assertThatThrownBy(
                            () ->
                                    OrderScopeContext.call(
                                            scope, () -> client.verifyShift(UUID.randomUUID())))
                    .hasMessage("DEPENDENCY_INVALID_RESPONSE");
        }
    }

    @Test
    void takeawayRequiresItsOwnVersionedKitchenReceiver() {
        env.withProperty("order.dependencies.kitchen.receive-url", url)
                .withProperty("order.dependencies.kitchen.service-credential", "Q".repeat(43));
        UUID event = UUID.randomUUID();
        String payload =
                json.writeValueAsString(
                        Map.of("eventId", event, "orderType", "TAKEAWAY", "schemaVersion", 2));
        assertThatThrownBy(
                        () ->
                                OrderScopeContext.call(
                                        scope,
                                        () -> {
                                            client.deliver("KITCHEN", payload);
                                            return null;
                                        }))
                .hasMessage("DEPENDENCY_NOT_CONFIGURED");
        assertThat(calls).hasValue(0);
        env.withProperty("order.dependencies.kitchen.receive-takeaway-url", url);
        response.set(
                json.writeValueAsString(
                        Map.of(
                                "success",
                                true,
                                "data",
                                Map.of("eventId", event, "durable", true))));
        assertThatCode(
                        () ->
                                OrderScopeContext.call(
                                        scope,
                                        () -> {
                                            client.deliver("KITCHEN", payload);
                                            return null;
                                        }))
                .doesNotThrowAnyException();
        assertThat(calls).hasValue(1);
    }

    @Test
    void branchPolicyMustBeScopedAndDoesNotDefaultMissingConfiguration() {
        assertThatThrownBy(() -> OrderScopeContext.call(scope, client::takeawayPolicy))
                .hasMessage("DEPENDENCY_NOT_CONFIGURED");
        env.withProperty("order.dependencies.branch.takeaway-policy-url", url)
                .withProperty("order.dependencies.branch.secret", "qa-branch-only");
        var policy =
                new TakeawayPolicy(
                        scope.tenantId(),
                        scope.branchId(),
                        true,
                        "Asia/Ho_Chi_Minh",
                        LocalTime.of(4, 0),
                        1,
                        9999999999L,
                        "p1",
                        Instant.now().minusSeconds(60),
                        Instant.now().plusSeconds(3600),
                        false,
                        null);
        response.set(json.writeValueAsString(Map.of("success", true, "data", policy)));
        assertThat(OrderScopeContext.call(scope, client::takeawayPolicy).timezone())
                .isEqualTo("Asia/Ho_Chi_Minh");
    }
}
