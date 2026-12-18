package com.bf.order.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.security.OrderDownstreamHeaders;
import com.bf.order.security.OrderScope;
import com.sun.net.httpserver.HttpServer;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class Us18PostPaymentAndRefundTest {

    private HttpServer server;
    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();
    private final MockEnvironment env = new MockEnvironment();
    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final OrderScope scope = new OrderScope(tenantId, branchId, userId, OrderScope.Role.MANAGER);

    private final List<JsonNode> consumeRequests = new CopyOnWriteArrayList<>();
    private final List<String> consumePaths = new CopyOnWriteArrayList<>();
    private final List<JsonNode> reverseRequests = new CopyOnWriteArrayList<>();
    private final List<JsonNode> cashflowRefundRequests = new CopyOnWriteArrayList<>();
    private final List<Map<String, List<String>>> inventoryHeaders = new CopyOnWriteArrayList<>();
    private final AtomicInteger consumeStatus = new AtomicInteger(200);
    private final AtomicInteger reverseStatus = new AtomicInteger(200);
    private OrderHttpDependencies client;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        server.createContext("/internal/inventory/consumptions", exchange -> {
            byte[] reqBytes = exchange.getRequestBody().readAllBytes();
            JsonNode body = json.readTree(reqBytes);
            inventoryHeaders.add(Map.copyOf(exchange.getRequestHeaders()));
            String path = exchange.getRequestURI().getPath();
            boolean isReverse = path.endsWith("/reverse");
            if (isReverse) {
                reverseRequests.add(body);
            } else {
                consumeRequests.add(body);
                consumePaths.add(path);
            }
            int code = isReverse ? reverseStatus.get() : consumeStatus.get();
            byte[] res = code == 200
                    ? json.writeValueAsBytes(Map.of("success", true, "data", Map.of("documentId", UUID.randomUUID())))
                    : json.writeValueAsBytes(Map.of("success", false, "message", "Upstream error"));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        server.createContext("/internal/cashflow/refund", exchange -> {
            JsonNode body = json.readTree(exchange.getRequestBody().readAllBytes());
            cashflowRefundRequests.add(body);
            UUID eventId = UUID.fromString(body.path("eventId").asText());
            byte[] res = json.writeValueAsBytes(
                    Map.of("success", true, "data", Map.of("eventId", eventId, "durable", true)));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        env.withProperty("order.dependencies.inventory.consume-url", baseUrl + "/internal/inventory/consumptions")
                .withProperty("order.dependencies.inventory.consume-sequenced-url",
                        baseUrl + "/internal/inventory/consumptions/sequenced")
                .withProperty("order.dependencies.inventory.reverse-url", baseUrl + "/internal/inventory/consumptions/reverse")
                .withProperty("order.dependencies.inventory.secret", "inventory-order-secret")
                .withProperty("order.dependencies.cashflow.refund-url", baseUrl + "/internal/cashflow/refund")
                .withProperty("order.dependencies.cashflow.secret", "cashflow-order-secret");
        client = new OrderHttpDependencies(env, new OrderDownstreamHeaders("gateway-secret"), json, 3000);
    }

    @AfterEach
    void tearDown() {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void consumptionWaitsForCommittedKitchenHistoryAndReplaysTheSamePart() throws Exception {
        var part = UUID.randomUUID();
        var line = UUID.randomUUID();
        var ticket = UUID.randomUUID();
        var area = UUID.randomUUID();
        var done = Instant.parse("2026-10-01T10:15:30Z");
        var message = json.writeValueAsString(Map.of("eventId", UUID.randomUUID(), "action", "CHECK_PART",
                "sourcePartId", part, "orderItemId", line, "kitchenEventId", ticket, "prepAreaId", area,
                "variantId", UUID.randomUUID(), "receivedAt", done.minusSeconds(10), "quantity", 1, "trigger", "DONE"));
        var stage = new AtomicInteger();
        server.createContext("/progress", exchange -> {
            exchange.getRequestBody().readAllBytes();
            var row = Map.of("partId", part, "ticketId", ticket, "prepAreaId", area, "quantity", 1, "doneAt", done);
            var facts = Map.of("tenantId", stage.get() == 0 ? UUID.randomUUID() : tenantId,
                    "branchId", branchId, "orderItemId", line,
                    "parts", List.of(Map.of("partId", part, "state", stage.get() == 2 ? "CANCELLED" : "IN_PROGRESS")),
                    "completions", stage.get() >= 3 ? List.of(row) : List.of());
            byte[] bytes = json.writeValueAsBytes(Map.of("success", true, "data", facts));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        env.withProperty("order.dependencies.kitchen.item-progress-url",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/progress")
                .withProperty("order.dependencies.kitchen.secret", "test-kitchen");
        OrderScopeContext.call(scope, () -> {
            assertThatThrownBy(() -> client.deliver("INVENTORY", message)).hasMessage("PART_CONSUMPTION_UNVERIFIED");
            env.setActiveProfiles("test");
            assertThatThrownBy(() -> client.deliver("INVENTORY", message)).hasMessage("PART_CONSUMPTION_UNVERIFIED");
            stage.set(1);
            assertThatThrownBy(() -> client.deliver("INVENTORY", message)).hasMessage("PART_STILL_COOKING");
            stage.set(2);
            client.deliver("INVENTORY", message);
            assertThat(consumeRequests).isEmpty();
            stage.set(3);
            client.deliver("INVENTORY", message);
            client.deliver("INVENTORY", message);
            return null;
        });
        assertThat(consumeRequests).hasSize(2);
        assertThat(consumeRequests.getFirst()).isEqualTo(consumeRequests.getLast());
        assertThat(consumeRequests.getFirst().path("sourcePartId").asText()).isEqualTo(part.toString());
        assertThat(consumeRequests.getFirst().path("occurredAt").asText()).isEqualTo(done.toString());
    }

    @Test
    void deliversInventoryConsumeAndReverseAndCashflowRefundEventsWithoutUnknownFields() throws Exception {
        UUID sourcePartId = UUID.randomUUID();
        UUID variantId = UUID.randomUUID();
        UUID optionId = UUID.randomUUID();
        Instant paidAt = Instant.now();

        String consumePayload = json.writeValueAsString(Map.of(
                "action", "CONSUME",
                "eventId", UUID.randomUUID(),
                "sourcePartId", sourcePartId,
                "variantId", variantId,
                "quantity", new BigDecimal("2"),
                "occurredAt", paidAt,
                "optionItemIds", List.of(optionId),
                "trigger", "DONE"));

        OrderScopeContext.call(scope, () -> {
            client.deliver("INVENTORY", consumePayload);
            return null;
        });

        assertThat(consumeRequests).hasSize(1);
        JsonNode sentConsume = consumeRequests.getFirst();
        assertThat(sentConsume.has("action")).isFalse();
        assertThat(sentConsume.has("eventId")).isFalse();
        assertThat(sentConsume.has("sourceEpoch")).isFalse();
        assertThat(consumePaths).containsExactly("/internal/inventory/consumptions");
        assertThat(sentConsume.path("sourcePartId").asText()).isEqualTo(sourcePartId.toString());
        assertThat(sentConsume.path("variantId").asText()).isEqualTo(variantId.toString());
        assertThat(sentConsume.path("trigger").asText()).isEqualTo("DONE");
        assertThat(inventoryHeaders.getFirst().get("X-user-id")).containsExactly(userId.toString());
        assertThat(inventoryHeaders.getFirst().get("X-internal-secret")).containsExactly("inventory-order-secret");

        UUID reverseOpKey = UUID.randomUUID();
        String reversePayload = json.writeValueAsString(Map.of(
                "action", "REVERSE_SALE",
                "eventId", reverseOpKey,
                "operationKey", reverseOpKey,
                "sourcePartId", sourcePartId,
                "reason", "Customer cancelled paid order"));

        OrderScopeContext.call(scope, () -> {
            client.deliver("INVENTORY", reversePayload);
            return null;
        });

        assertThat(reverseRequests).hasSize(1);
        JsonNode sentReverse = reverseRequests.getFirst();
        assertThat(sentReverse.has("action")).isFalse();
        assertThat(sentReverse.path("operationKey").asText()).isEqualTo(reverseOpKey.toString());
        assertThat(sentReverse.path("sourcePartId").asText()).isEqualTo(sourcePartId.toString());
        assertThat(sentReverse.path("reason").asText()).isEqualTo("Customer cancelled paid order");

        UUID refundEventId = UUID.randomUUID();
        String cashflowRefundPayload = json.writeValueAsString(Map.ofEntries(
                Map.entry("action", "ORDER_REFUND"),
                Map.entry("eventId", refundEventId),
                Map.entry("tenantId", tenantId),
                Map.entry("branchId", branchId),
                Map.entry("shiftId", UUID.randomUUID()),
                Map.entry("orderId", UUID.randomUUID()),
                Map.entry("refundId", UUID.randomUUID()),
                Map.entry("paymentMethod", "CASH"),
                Map.entry("amount", new BigDecimal("95000")),
                Map.entry("reason", "Wrong order"),
                Map.entry("occurredAt", paidAt)));

        OrderScopeContext.call(scope, () -> {
            client.deliver("CASHFLOW", cashflowRefundPayload);
            return null;
        });

        assertThat(cashflowRefundRequests).hasSize(1);
        assertThat(cashflowRefundRequests.getFirst().has("action")).isFalse();
        assertThat(cashflowRefundRequests.getFirst().path("eventId").asText()).isEqualTo(refundEventId.toString());
    }

    @Test
    void sendsTheSameSourcePositionOnRetryOnlyToSequencedIngress() {
        var event = json.createObjectNode();
        event.put("action", "CONSUME");
        event.put("trigger", "DONE");
        var eventId = UUID.randomUUID().toString();
        var epoch = UUID.randomUUID().toString();
        event.put("eventId", eventId);
        event.put("sourceEpoch", epoch);
        event.put("sourceSequence", 9L);
        event.put("sourcePartId", UUID.randomUUID().toString());
        event.put("variantId", UUID.randomUUID().toString());
        event.put("quantity", 1);
        event.put("occurredAt", Instant.now().toString());
        event.putArray("optionItemIds");

        OrderScopeContext.call(scope, () -> {
            client.deliver("INVENTORY", event.toString());
            client.deliver("INVENTORY", event.toString());
            return null;
        });

        assertThat(consumePaths).containsExactly(
                "/internal/inventory/consumptions/sequenced", "/internal/inventory/consumptions/sequenced");
        assertThat(consumeRequests.getFirst()).isEqualTo(consumeRequests.getLast());
        var sent = consumeRequests.getFirst();
        assertThat(sent.path("sourceEventId").asText()).isEqualTo(eventId);
        assertThat(sent.path("sourceEpoch").asText()).isEqualTo(epoch);
        assertThat(sent.path("sourceSequence").asLong()).isEqualTo(9);
        consumeRequests.clear();

        env.withProperty("order.dependencies.inventory.consume-sequenced-url",
                env.getRequiredProperty("order.dependencies.inventory.consume-url"));
        assertThatThrownBy(() -> OrderScopeContext.call(scope, () -> {
            client.deliver("INVENTORY", event.toString());
            return null;
        })).isInstanceOf(OrderFailure.class).extracting(ex -> ((OrderFailure) ex).code())
                .isEqualTo("DEPENDENCY_CONFIGURATION_INVALID");

        event.remove("sourceSequence");
        assertThatThrownBy(() -> OrderScopeContext.call(scope, () -> {
            client.deliver("INVENTORY", event.toString());
            return null;
        })).isInstanceOf(OrderFailure.class).extracting(ex -> ((OrderFailure) ex).code())
                .isEqualTo("INVALID_CONSUMPTION_SOURCE_POSITION");
        assertThat(consumeRequests).isEmpty();
    }

    @Test
    void neverForwardsLegacyPaymentOrMissingTriggerAsConsumption() throws Exception {
        for (String invalid : List.of("PAID", "", "OTHER")) {
            var payload = json.createObjectNode();
            payload.put("eventId", UUID.randomUUID().toString());
            payload.put("action", "CONSUME");
            if (!invalid.isEmpty()) {
                payload.put("trigger", invalid);
            }
            assertThatThrownBy(() -> OrderScopeContext.call(scope, () -> {
                client.deliver("INVENTORY", payload.toString());
                return null;
            })).isInstanceOf(OrderFailure.class)
                    .extracting(ex -> ((OrderFailure) ex).code())
                    .isEqualTo("INVALID_CONSUMPTION_TRIGGER");
        }
        assertThat(consumeRequests).isEmpty();
    }

    @Test
    void inventoryFailureRaisesRetryableOrderFailureForOutboxBackoff() throws Exception {
        consumeStatus.set(503);
        String consumePayload = json.writeValueAsString(Map.of(
                "action", "CONSUME",
                "eventId", UUID.randomUUID(),
                "sourcePartId", UUID.randomUUID(),
                "variantId", UUID.randomUUID(),
                "quantity", BigDecimal.ONE,
                "occurredAt", Instant.now(),
                "optionItemIds", List.of(),
                "trigger", "SENT_WITHOUT_KDS"));

        assertThatThrownBy(() -> OrderScopeContext.call(scope, () -> {
            client.deliver("INVENTORY", consumePayload);
            return null;
        }))
                .isInstanceOf(OrderFailure.class)
                .extracting(ex -> ((OrderFailure) ex).code())
                .isEqualTo("DEPENDENCY_REJECTED_REQUEST");

        reverseStatus.set(404);
        UUID opKey = UUID.randomUUID();
        String reversePayload = json.writeValueAsString(Map.of(
                "action", "REVERSE_SALE",
                "eventId", opKey,
                "operationKey", opKey,
                "sourcePartId", UUID.randomUUID(),
                "reason", "Wait for consumption"));

        assertThatThrownBy(() -> OrderScopeContext.call(scope, () -> {
            client.deliver("INVENTORY", reversePayload);
            return null;
        }))
                .isInstanceOf(OrderFailure.class)
                .extracting(ex -> ((OrderFailure) ex).code())
                .isEqualTo("DEPENDENCY_REJECTED_REQUEST");
    }

    @Test
    void orderRefundTransitionsPaidToRefundedAndReleasesTable() {
        Instant now = Instant.now();
        Order order = new Order(
                UUID.randomUUID(),
                tenantId,
                branchId,
                new Order.OpenShift(UUID.randomUUID(), tenantId, branchId, "OPEN"),
                UUID.randomUUID(),
                userId,
                now,
                Order.Source.POS,
                Order.Type.DINE_IN);
        Order.Quote quote = new Order.Quote(
                UUID.randomUUID(),
                new BigDecimal("50000"),
                new BigDecimal("8"),
                UUID.randomUUID(),
                "v1",
                now,
                List.of());
        order.add(new Order.Item(UUID.randomUUID(), quote, 1, null, Order.Progress.DRAFT, userId, now));

        assertThatThrownBy(() -> order.refund("Not paid yet"))
                .isInstanceOf(OrderFailure.class)
                .extracting(ex -> ((OrderFailure) ex).code())
                .isEqualTo("ORDER_NOT_REFUNDABLE");

        order.recordPayment(UUID.randomUUID(), "CASH", new BigDecimal("50000"), null, userId, now);
        assertThat(order.status()).isEqualTo(Order.Status.PAID);
        assertThat(order.holdsTable()).isTrue();

        assertThatThrownBy(() -> order.refund("   "))
                .isInstanceOf(OrderFailure.class)
                .extracting(ex -> ((OrderFailure) ex).code())
                .isEqualTo("INVALID_REFUND_REASON");

        order.refund("Customer returned dish");
        assertThat(order.status()).isEqualTo(Order.Status.REFUNDED);
        assertThat(order.holdsTable()).isFalse();

        assertThatThrownBy(() -> order.refund("Second refund"))
                .isInstanceOf(OrderFailure.class)
                .extracting(ex -> ((OrderFailure) ex).code())
                .isEqualTo("ORDER_NOT_REFUNDABLE");
    }
}
