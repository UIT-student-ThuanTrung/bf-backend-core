package com.bf.order.integration;

import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.ManualDiscountCalculator;
import com.bf.order.domain.ServiceFeeCalculator;
import com.bf.order.security.OrderDownstreamHeaders;
import com.bf.order.security.OrderScope;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderIntegrationE2ETest {

    private HttpServer server;
    private final MockEnvironment env = new MockEnvironment()
            .withProperty("bf.service-trust.allow-loopback-http", "true")
            .withProperty("bf.service-trust.environment", "isolated-qa")
            .withProperty("bf.service-trust.qa-run-id", UUID.randomUUID().toString().replace("-", ""));
    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();
    private final UUID categoryId = UUID.randomUUID();
    private final UUID prepAreaId = UUID.randomUUID();
    // Synthetic credentials for mock transport compatibility only; not provider trust evidence.
    private final String catalogCredential = "C".repeat(43);
    private final String kitchenCredential = "K".repeat(43);
    private volatile JsonNode catalogRequest, routingRequest;
    private volatile Map<String, List<String>> catalogHeaders, routingHeaders;
    private final List<JsonNode> kitchenPayloads = new CopyOnWriteArrayList<>();
    private final List<Map<String, List<String>>> deliveryHeaders = new CopyOnWriteArrayList<>();
    private volatile boolean kitchenDurable = true;
    private final OrderScope scope = new OrderScope(tenantId, branchId, userId, OrderScope.Role.WAITER);

    private OrderHttpDependencies client;
    private String baseUrl;

    @BeforeEach
    void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        // Mock 1: Cashflow verify-shift & receive
        server.createContext("/internal/cashflow/verify-shift", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            UUID shiftId = UUID.fromString(body.path("shiftId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "shiftId", shiftId, "tenantId", tenantId, "branchId", branchId, "status", "OPEN"
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        server.createContext("/internal/cashflow/receive", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            UUID eventId = UUID.fromString(body.path("eventId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "eventId", eventId, "durable", true
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        // Mock 2: Table verify-table & receive
        server.createContext("/internal/v1/tables/verify-table", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            UUID tableId = UUID.fromString(body.path("tableId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "tableId", tableId, "tenantId", tenantId, "branchId", branchId, "active", true, "status", "AVAILABLE"
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        server.createContext("/internal/v1/tables/receive", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            UUID eventId = UUID.fromString(body.path("eventId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "eventId", eventId, "durable", true
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        // Mock 3: Catalog v2 facts; Catalog never supplies the authoritative route.
        server.createContext("/internal/catalog/v2/sales-quote", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            catalogRequest = body;
            catalogHeaders = Map.copyOf(exchange.getRequestHeaders());
            UUID variantId = UUID.fromString(body.path("variantId").asText());
            var facts = json.createObjectNode().put("schemaVersion", 2)
                    .put("requestId", body.path("requestId").asText())
                    .put("tenantId", tenantId.toString()).put("branchId", branchId.toString())
                    .put("productId", productId.toString()).put("categoryId", categoryId.toString())
                    .put("variantId", variantId.toString()).put("unitPriceSnapshot", 45000)
                    .put("vatRate", 8).put("revision", "v1.0").put("verifiedAt", Instant.now().toString());
            facts.putArray("options");
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", facts));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        // Mock 3b: Kitchen v2 resolves the Catalog-authoritative product/category pair.
        server.createContext("/internal/v2/kitchen/route-items", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            routingRequest = body;
            routingHeaders = Map.copyOf(exchange.getRequestHeaders());
            var result = json.createObjectNode().put("schemaVersion", 2)
                    .put("requestId", body.path("requestId").asText())
                    .put("tenantId", tenantId.toString()).put("branchId", branchId.toString());
            var item = body.path("items").get(0);
            result.putArray("items").addObject().put("itemKey", item.path("itemKey").asText())
                    .put("productId", productId.toString()).put("categoryId", categoryId.toString())
                    .put("prepAreaId", prepAreaId.toString()).put("matchedBy", "PRODUCT");
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", result));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        // Mock 4: Recipe reference-set
        server.createContext("/internal/recipes/v2/reference-set", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            UUID variantId = UUID.fromString(body.path("variantId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "recipes", List.of(Map.of(
                            "recipeId", UUID.randomUUID(),
                            "ownerType", "PRODUCT_VARIANT",
                            "ownerId", variantId,
                            "version", 1
                    )), "capture", Map.of("schemaVersion", 2, "requestId", body.path("requestId"), "tenantId", body.path("tenantId"),
                            "branchId", body.path("branchId"), "variantId", body.path("variantId"), "selectedOptionItemIds", body.path("optionItemIds"),
                            "toppingOptionItemIds", List.of(), "resolvedAt", Instant.now().toString(), "status", "COMPLETE", "problems", List.of())
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        // Mock 5: Kitchen receive & receive-takeaway
        server.createContext("/internal/kitchen/receive", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            kitchenPayloads.add(body);
            deliveryHeaders.add(Map.copyOf(exchange.getRequestHeaders()));
            UUID eventId = UUID.fromString(body.path("eventId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "eventId", eventId, "durable", kitchenDurable
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        server.createContext("/internal/kitchen/receive-takeaway", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            kitchenPayloads.add(body);
            deliveryHeaders.add(Map.copyOf(exchange.getRequestHeaders()));
            UUID eventId = UUID.fromString(body.path("eventId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "eventId", eventId, "durable", kitchenDurable
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        server.createContext("/internal/kitchen/cancel-item", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            UUID eventId = UUID.fromString(body.path("eventId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "eventId", eventId, "durable", true
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        server.createContext("/internal/kitchen/move-table", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            UUID eventId = UUID.fromString(body.path("eventId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "eventId", eventId, "durable", true
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        env.withProperty("order.dependencies.cashflow.verify-shift-url", baseUrl + "/internal/cashflow/verify-shift")
                .withProperty("order.dependencies.cashflow.receive-url", baseUrl + "/internal/cashflow/receive")
                .withProperty("order.dependencies.cashflow.secret", "cashflow-secret")
                .withProperty("order.dependencies.table.verify-table-url", baseUrl + "/internal/v1/tables/verify-table")
                .withProperty("order.dependencies.table.receive-url", baseUrl + "/internal/v1/tables/receive")
                .withProperty("order.dependencies.table.secret", "table-secret")
                .withProperty("order.dependencies.catalog.sales-quote-v2-url", baseUrl + "/internal/catalog/v2/sales-quote")
                .withProperty("order.dependencies.catalog.service-credential", catalogCredential)
                .withProperty("order.dependencies.recipe.reference-set-v2-url", baseUrl + "/internal/recipes/v2/reference-set")
                .withProperty("order.dependencies.recipe.service-credential", "R".repeat(43))
                .withProperty("order.dependencies.kitchen.receive-url", baseUrl + "/internal/kitchen/receive")
                .withProperty("order.dependencies.kitchen.receive-takeaway-url", baseUrl + "/internal/kitchen/receive-takeaway")
                .withProperty("order.dependencies.kitchen.route-items-v2-url", baseUrl + "/internal/v2/kitchen/route-items")
                .withProperty("order.dependencies.kitchen.service-credential", kitchenCredential)
                .withProperty("order.dependencies.kitchen.cancel-item-url", baseUrl + "/internal/kitchen/cancel-item")
                .withProperty("order.dependencies.kitchen.move-table-url", baseUrl + "/internal/kitchen/move-table")
                .withProperty("order.dependencies.kitchen.secret", "kitchen-secret");

        client = new OrderHttpDependencies(env, new OrderDownstreamHeaders("qa-gateway"), json, 3000);
    }

    @AfterEach
    void tearDown() {
        client.close();
        server.stop(0);
        OrderScopeContext.clear();
    }

    @Test
    void verifyFullOrderDownstreamContractFlow() {
        OrderScopeContext.call(scope, () -> {
            // 1. Verify CashShift OPEN
            UUID shiftId = UUID.randomUUID();
            var shift = client.verifyShift(shiftId);
            assertThat(shift.status()).isEqualTo("OPEN");
            assertThat(shift.shiftId()).isEqualTo(shiftId);

            // 2. Verify Table AVAILABLE
            UUID tableId = UUID.randomUUID();
            client.verifyTable(tableId);

            // 3. Get Sales Quote from Catalog
            UUID variantId = UUID.randomUUID();
            var quote = client.quote(new ItemInput(variantId, 1, List.of(), "no note"));
            assertThat(quote.variantId()).isEqualTo(variantId);
            assertThat(quote.unitPriceSnapshot()).isEqualByComparingTo(new BigDecimal("45000"));
            assertThat(quote.vatRate()).isEqualByComparingTo(new BigDecimal("8"));
            assertThat(quote.prepAreaId()).isEqualTo(prepAreaId);
            assertThat(catalogRequest.path("schemaVersion").asInt()).isEqualTo(2);
            assertThat(catalogRequest.path("requestId").asText()).isNotBlank();
            assertThat(catalogRequest.path("tenantId").asText()).isEqualTo(tenantId.toString());
            assertThat(catalogRequest.path("branchId").asText()).isEqualTo(branchId.toString());
            assertThat(catalogRequest.path("variantId").asText()).isEqualTo(variantId.toString());
            assertThat(routingRequest.path("schemaVersion").asInt()).isEqualTo(2);
            assertThat(routingRequest.path("requestId").asText()).isNotBlank();
            assertThat(routingRequest.path("tenantId").asText()).isEqualTo(tenantId.toString());
            assertThat(routingRequest.path("branchId").asText()).isEqualTo(branchId.toString());
            var routedItem = routingRequest.path("items").get(0);
            assertThat(routedItem.path("itemKey").asText()).isNotBlank();
            assertThat(routedItem.path("productId").asText()).isEqualTo(productId.toString());
            assertThat(routedItem.path("categoryId").asText()).isEqualTo(categoryId.toString());
            assertServiceHeaders(catalogHeaders, catalogCredential);
            assertServiceHeaders(routingHeaders, kitchenCredential);

            // 4. Resolve Recipe References
            var orderItem = new Order.Item(
                    UUID.randomUUID(), quote, 1, "no note", Order.Progress.DRAFT, userId, Instant.now()
            );
            var refs = client.references(orderItem);
            assertThat(refs.recipes()).hasSize(1);
            assertThat(refs.recipes().getFirst().ownerId()).isEqualTo(variantId);

            // 5. Deliver Table Event with Durable ACK
            UUID tableEventId = UUID.randomUUID();
            String tablePayload = json.writeValueAsString(Map.of(
                    "eventId", tableEventId,
                    "tableId", tableId,
                    "orderId", UUID.randomUUID(),
                    "claimEpoch", 1,
                    "orderVersion", 1,
                    "status", "OCCUPIED",
                    "occurredAt", Instant.now()
            ));
            client.deliver("TABLE", tablePayload);

            // 6. Deliver Kitchen Dine-in Event with Durable ACK
            UUID kitchenEventId = UUID.randomUUID();
            String kitchenPayload = json.writeValueAsString(Map.of(
                    "eventId", kitchenEventId,
                    "orderId", UUID.randomUUID(),
                    "batchId", UUID.randomUUID(),
                    "ticketId", UUID.randomUUID(),
                    "prepAreaId", quote.prepAreaId(),
                    "committedAt", Instant.now(),
                    "parts", List.of(),
                    "items", List.of()
            ));
            client.deliver("KITCHEN", kitchenPayload);

            // 7. Deliver Kitchen Takeaway Event with Durable ACK
            UUID takeawayEventId = UUID.randomUUID();
            Map<String, Object> takeawayMap = new LinkedHashMap<>();
            takeawayMap.put("schemaVersion", 2);
            takeawayMap.put("eventId", takeawayEventId);
            takeawayMap.put("orderId", UUID.randomUUID());
            takeawayMap.put("batchId", UUID.randomUUID());
            takeawayMap.put("ticketId", UUID.randomUUID());
            takeawayMap.put("prepAreaId", quote.prepAreaId());
            takeawayMap.put("committedAt", Instant.now());
            takeawayMap.put("orderType", "TAKEAWAY");
            takeawayMap.put("queueNo", "005");
            takeawayMap.put("businessDate", LocalDate.now());
            takeawayMap.put("parts", List.of());
            takeawayMap.put("items", List.of());

            String takeawayPayload = json.writeValueAsString(takeawayMap);
            client.deliver("KITCHEN", takeawayPayload);
            assertThat(kitchenPayloads).hasSize(2);
            assertThat(kitchenPayloads.get(0).path("prepAreaId").asText()).isEqualTo(prepAreaId.toString());
            assertThat(kitchenPayloads.get(1).path("prepAreaId").asText()).isEqualTo(prepAreaId.toString());
            assertThat(kitchenPayloads.get(1).path("orderType").asText()).isEqualTo("TAKEAWAY");
            deliveryHeaders.forEach(headers -> assertServiceHeaders(headers, kitchenCredential));

            // 8. Deliver Cashflow Order Paid Event with Durable ACK
            UUID cashflowEventId = UUID.randomUUID();
            String cashflowPayload = json.writeValueAsString(Map.of(
                    "eventId", cashflowEventId,
                    "tenantId", tenantId,
                    "branchId", branchId,
                    "shiftId", shiftId,
                    "orderId", UUID.randomUUID(),
                    "paymentId", UUID.randomUUID(),
                    "paymentMethod", "CASH",
                    "amount", 120000,
                    "occurredAt", Instant.now()
            ));
            client.deliver("CASHFLOW", cashflowPayload);

            // 9. Deliver Kitchen Item Cancelled Event with Durable ACK
            UUID cancelEventId = UUID.randomUUID();
            String cancelPayload = json.writeValueAsString(Map.of(
                    "action", "ITEM_CANCELLED",
                    "eventId", cancelEventId,
                    "orderId", UUID.randomUUID(),
                    "orderItemId", UUID.randomUUID(),
                    "reason", "CUSTOMER_CHANGED_MIND"
            ));
            client.deliver("KITCHEN", cancelPayload);

            // 10. Deliver Kitchen Table Moved Event with Durable ACK
            UUID moveEventId = UUID.randomUUID();
            String movePayload = json.writeValueAsString(Map.of(
                    "action", "TABLE_MOVED",
                    "eventId", moveEventId,
                    "orderId", UUID.randomUUID(),
                    "oldTableId", tableId,
                    "newTableId", UUID.randomUUID()
            ));
            client.deliver("KITCHEN", movePayload);

            return null;
        });
    }

    @Test
    void bothKitchenDeliveryProfilesRequireDurableAck() {
        kitchenDurable = false;
        for (String type : List.of("DINE_IN", "TAKEAWAY")) {
            String payload = json.writeValueAsString(Map.of("eventId", UUID.randomUUID(),
                    "orderType", type, "prepAreaId", prepAreaId));
            assertThatThrownBy(() -> OrderScopeContext.call(scope, () -> {
                client.deliver("KITCHEN", payload);
                return null;
            })).isInstanceOf(OrderFailure.class).hasMessage("DURABLE_ACK_REQUIRED");
        }
        assertThat(kitchenPayloads).hasSize(2);
        assertThat(kitchenPayloads).allSatisfy(payload ->
                assertThat(payload.path("prepAreaId").asText()).isEqualTo(prepAreaId.toString()));
        deliveryHeaders.forEach(headers -> assertServiceHeaders(headers, kitchenCredential));
    }

    private void assertServiceHeaders(Map<String, List<String>> headers, String credential) {
        assertThat(header(headers, "Authorization")).containsExactly("Bearer " + credential);
        assertThat(header(headers, "X-Tenant-Id")).containsExactly(tenantId.toString());
        assertThat(header(headers, "X-Branch-Id")).containsExactly(branchId.toString());
        assertThat(headers.keySet()).noneMatch(name -> name.equalsIgnoreCase("X-Internal-Secret")
                || name.equalsIgnoreCase("X-User-Id") || name.equalsIgnoreCase("X-User-Role"));
    }

    private static List<String> header(Map<String, List<String>> headers, String name) {
        return headers.entrySet().stream().filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue).findFirst().orElse(List.of());
    }

    @Test
    void orderAdvancedTableOperations() {
        OrderScopeContext.call(scope, () -> {
            UUID orderId = UUID.randomUUID();
            UUID shiftId = UUID.randomUUID();
            UUID tableId = UUID.randomUUID();
            UUID newTableId = UUID.randomUUID();
            var shift = new Order.OpenShift(shiftId, tenantId, branchId, "OPEN");

            var order = new Order(orderId, tenantId, branchId, shift, tableId, userId, Instant.now(), Order.Source.POS);
            UUID item1Id = UUID.randomUUID();
            UUID item2Id = UUID.randomUUID();
            var quote = new Order.Quote(UUID.randomUUID(), new BigDecimal("40000"), new BigDecimal("8"),
                    UUID.randomUUID(), "v1", Instant.now(), List.of());
            order.add(new Order.Item(item1Id, quote, 1, null, Order.Progress.DRAFT, userId, Instant.now()));
            order.add(new Order.Item(item2Id, quote, 2, null, Order.Progress.DRAFT, userId, Instant.now()));

            // Total: 40,000 + 80,000 = 120,000 VND
            assertThat(order.totals().gross()).isEqualByComparingTo("120000");

            // Cancel item 1 (40,000 VND)
            order.cancelItem(item1Id, "OUT_OF_STOCK", userId, true);
            assertThat(order.items().stream().filter(i -> i.orderItemId().equals(item1Id)).findFirst().get().status())
                    .isEqualTo(Order.Progress.CANCELLED);
            // Recalculated total should only be item 2 = 80,000 VND
            assertThat(order.totals().gross()).isEqualByComparingTo("80000");

            // Move table
            order.moveTable(newTableId);
            assertThat(order.tableId()).isEqualTo(newTableId);
            assertThat(order.holdsTable()).isTrue();

            return null;
        });
    }

    @Test
    void orderDiscountFeeAndPaymentLifecycle() {
        OrderScopeContext.call(scope, () -> {
            UUID orderId = UUID.randomUUID();
            UUID shiftId = UUID.randomUUID();
            UUID tableId = UUID.randomUUID();
            var shift = new Order.OpenShift(shiftId, tenantId, branchId, "OPEN");

            var order = new Order(orderId, tenantId, branchId, shift, tableId, userId, Instant.now(), Order.Source.POS);
            assertThat(order.holdsTable()).isTrue();
            assertThat(order.status()).isEqualTo(Order.Status.DRAFT);

            // Add 2 items: 50,000 VND each, 8% VAT
            UUID item1Id = UUID.randomUUID();
            UUID item2Id = UUID.randomUUID();
            var quote = new Order.Quote(UUID.randomUUID(), new BigDecimal("50000"), new BigDecimal("8"),
                    UUID.randomUUID(), "v1", Instant.now(), List.of());
            order.add(new Order.Item(item1Id, quote, 1, null, Order.Progress.DRAFT, userId, Instant.now()));
            order.add(new Order.Item(item2Id, quote, 1, null, Order.Progress.DRAFT, userId, Instant.now()));

            // Subtotal gross = 100,000 VND
            assertThat(order.totals().gross()).isEqualByComparingTo("100000");

            // Apply 10% line discount on item1 (5,000 VND) and 10,000 VND order discount
            var lineAdj = new ManualDiscountCalculator.LineAdjustment(item1Id,
                    new ManualDiscountCalculator.AdjustmentInput(
                            ManualDiscountCalculator.AdjustmentType.PERCENT,
                            new BigDecimal("10"), "PROMO_LINE"));
            var orderAdj = new ManualDiscountCalculator.AdjustmentInput(
                    ManualDiscountCalculator.AdjustmentType.AMOUNT,
                    new BigDecimal("10000"), "VIP_ORDER");

            order.applyDiscounts(orderAdj, List.of(lineAdj), userId, Instant.now());

            // Total discount = 5,000 (line) + 10,000 (order) = 15,000 VND
            // Merchandise gross after discount = 85,000 VND
            assertThat(order.totals().gross()).isEqualByComparingTo("85000");
            assertThat(order.lineDiscounts()).isNotEmpty();
            assertThat(order.orderDiscount()).isNotNull();

            // Apply 5% Service Fee on discounted merchandise (5% of 85,000 = 4,250 VND)
            order.applyServiceFee(ServiceFeeCalculator.Mode.ENABLED, "v1",
                    new BigDecimal("5"), "POST_DISCOUNT", Instant.now());
            assertThat(order.serviceFee().amount()).isEqualByComparingTo("4250");

            // Final payable = 85,000 + 4,250 = 89,250 VND
            assertThat(order.finalPayable()).isEqualByComparingTo("89250");
            assertThat(order.balanceDue()).isEqualByComparingTo("89250");

            // Split payment 1: 50,000 VND
            var p1 = order.recordPayment(UUID.randomUUID(), "CASH", new BigDecimal("50000"), "CASH-REC", userId, Instant.now());
            assertThat(order.status()).isEqualTo(Order.Status.DRAFT);
            assertThat(order.balanceDue()).isEqualByComparingTo("39250");
            assertThat(order.holdsTable()).isTrue();

            // Split payment 2: 39,250 VND (full settlement)
            var p2 = order.recordPayment(UUID.randomUUID(), "VIETQR", new BigDecimal("39250"), "TX-QR-88", userId, Instant.now());
            assertThat(order.status()).isEqualTo(Order.Status.PAID);
            assertThat(order.balanceDue()).isEqualByComparingTo("0");
            assertThat(order.holdsTable()).isTrue(); // v3.6: PAID does not mean guests left.
            assertThat(order.paidSnapshot()).isNotNull();
            var paidSnapshot = order.paidSnapshot();
            var paidTotal = order.paidTotal();
            order.releaseTable();
            assertThat(order.holdsTable()).isFalse();
            assertThat(order.paidSnapshot()).isSameAs(paidSnapshot);
            assertThat(order.paidTotal()).isEqualByComparingTo(paidTotal);

            return null;
        });
    }
}
