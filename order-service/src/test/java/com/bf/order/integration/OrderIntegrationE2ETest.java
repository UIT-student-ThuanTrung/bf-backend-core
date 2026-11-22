package com.bf.order.integration;

import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.security.OrderDownstreamHeaders;
import com.bf.order.security.OrderScope;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

class OrderIntegrationE2ETest {

    private HttpServer server;
    private final MockEnvironment env = new MockEnvironment();
    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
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

        // Mock 3: Catalog sales-quote
        server.createContext("/internal/catalog/sales-quote", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            UUID variantId = UUID.fromString(body.path("variantId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "variantId", variantId,
                    "unitPriceSnapshot", 45000,
                    "vatRate", 8,
                    "prepAreaId", UUID.randomUUID(),
                    "revision", "v1.0",
                    "verifiedAt", Instant.now().toString(),
                    "options", List.of()
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        // Mock 4: Recipe reference-set
        server.createContext("/internal/recipes/reference-set", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            UUID variantId = UUID.fromString(body.path("variantId").asText());
            byte[] res = json.writeValueAsBytes(Map.of("success", true, "data", Map.of(
                    "recipes", List.of(Map.of(
                            "recipeId", UUID.randomUUID(),
                            "ownerType", "PRODUCT_VARIANT",
                            "ownerId", variantId,
                            "version", 1
                    ))
            )));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, res.length);
            exchange.getResponseBody().write(res);
            exchange.close();
        });

        // Mock 5: Kitchen receive & receive-takeaway
        server.createContext("/internal/kitchen/receive", exchange -> {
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

        server.createContext("/internal/kitchen/receive-takeaway", exchange -> {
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
                .withProperty("order.dependencies.catalog.sales-quote-url", baseUrl + "/internal/catalog/sales-quote")
                .withProperty("order.dependencies.catalog.secret", "catalog-secret")
                .withProperty("order.dependencies.recipe.reference-set-url", baseUrl + "/internal/recipes/reference-set")
                .withProperty("order.dependencies.recipe.secret", "recipe-secret")
                .withProperty("order.dependencies.kitchen.receive-url", baseUrl + "/internal/kitchen/receive")
                .withProperty("order.dependencies.kitchen.receive-takeaway-url", baseUrl + "/internal/kitchen/receive-takeaway")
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
            var lineAdj = new com.bf.order.domain.ManualDiscountCalculator.LineAdjustment(item1Id,
                    new com.bf.order.domain.ManualDiscountCalculator.AdjustmentInput(
                            com.bf.order.domain.ManualDiscountCalculator.AdjustmentType.PERCENT,
                            new BigDecimal("10"), "PROMO_LINE"));
            var orderAdj = new com.bf.order.domain.ManualDiscountCalculator.AdjustmentInput(
                    com.bf.order.domain.ManualDiscountCalculator.AdjustmentType.AMOUNT,
                    new BigDecimal("10000"), "VIP_ORDER");

            order.applyDiscounts(orderAdj, List.of(lineAdj), userId, Instant.now());

            // Total discount = 5,000 (line) + 10,000 (order) = 15,000 VND
            // Merchandise gross after discount = 85,000 VND
            assertThat(order.totals().gross()).isEqualByComparingTo("85000");
            assertThat(order.lineDiscounts()).isNotEmpty();
            assertThat(order.orderDiscount()).isNotNull();

            // Apply 5% Service Fee on discounted merchandise (5% of 85,000 = 4,250 VND)
            order.applyServiceFee(com.bf.order.domain.ServiceFeeCalculator.Mode.ENABLED, "v1",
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
            assertThat(order.holdsTable()).isFalse(); // Table released upon payment!
            assertThat(order.paidSnapshot()).isNotNull();

            return null;
        });
    }
}
