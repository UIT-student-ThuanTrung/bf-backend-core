package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.cashflow.cashbook.CashbookApi;
import com.bf.cashflow.shift.Settlement;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.imageio.ImageIO;

/** Real HTTP/security/transactions and forced-RLS PostgreSQL, using the existing owned fixture. */
@Tag("cashflow-postgres")
class CashbookPostgresTest {
    private static final UUID ACTOR = UUID.randomUUID();

    private static HttpServer providers;
    private static final UUID FIRST = UUID.randomUUID();
    private static final UUID SECOND = UUID.randomUUID();
    private static final AtomicBoolean LOSE_ACK = new AtomicBoolean();

    @BeforeAll
    static void start() throws IOException {
        providers = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        providers.createContext(
                "/api/v1/auth/pos-devices/current",
                exchange -> {
                    var device =
                            "Bearer second"
                                            .equals(
                                                    exchange.getRequestHeaders()
                                                            .getFirst("Authorization"))
                                    ? SECOND
                                    : FIRST;
                    var tenant = OrderPaymentPostgresTest.tenant;
                    var branch = OrderPaymentPostgresTest.branch;
                    var result =
                            OrderPaymentPostgresTest.json.writeValueAsBytes(
                                    Map.of(
                                            "success",
                                            true,
                                            "data",
                                            Map.of(
                                                    "actorId",
                                                    ACTOR,
                                                    "tenantId",
                                                    tenant,
                                                    "branchId",
                                                    branch,
                                                    "device",
                                                    Map.of(
                                                            "deviceId",
                                                            device,
                                                            "tenantId",
                                                            tenant,
                                                            "branchId",
                                                            branch,
                                                            "label",
                                                            "Desk",
                                                            "deviceType",
                                                            "POS",
                                                            "status",
                                                            "ACTIVE"))));
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, result.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(result);
                    }
                });
        providers.createContext(
                "/internal/inventory/receipt-drawers",
                exchange -> {
                    var input = OrderPaymentPostgresTest.json.readTree(exchange.getRequestBody());
                    var result =
                            OrderPaymentPostgresTest.json.writeValueAsBytes(
                                    Map.of("success", true, "data", input));
                    var status =
                            "OPEN".equals(input.path("phase").asText()) && LOSE_ACK.getAndSet(false)
                                    ? 503
                                    : 200;
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status, result.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(result);
                    }
                });
        providers.createContext(
                "/internal/v1/orders/shifts/",
                exchange -> {
                    var payload = new HashMap<String, Object>();
                    payload.put("tenantId", OrderPaymentPostgresTest.tenant);
                    payload.put("branchId", OrderPaymentPostgresTest.branch);
                    payload.put("shiftId", exchange.getRequestURI().getPath().split("/")[5]);
                    for (String key :
                            List.of(
                                    "orders",
                                    "cancelled",
                                    "cash",
                                    "vietqr",
                                    "other",
                                    "card",
                                    "discounts",
                                    "refunds")) {
                        payload.put(key, 0);
                    }
                    payload.put("orders", 3);
                    payload.put("cancelled", 1);
                    payload.put("dineInOrders", 1);
                    payload.put("takeawayOrders", 2);
                    byte[] body =
                            OrderPaymentPostgresTest.json.writeValueAsBytes(
                                    Map.of("success", true, "data", payload));
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(BLOCK_CLOSE.get() ? 409 : 200, body.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(body);
                    }
                });
        providers.createContext(
                "/internal/cashflow/shift-pin",
                exchange -> {
                    var input = OrderPaymentPostgresTest.json.readTree(exchange.getRequestBody());
                    var decision =
                            input.path("closer").isNull() || input.path("closer").isMissingNode()
                                    ? "FORCE_CLOSE_VERIFIED"
                                    : "VARIANCE_VERIFIED";
                    if (!"1234".equals(input.path("pin").asText())) {
                        decision = "DENIED";
                    }
                    byte[] body =
                            OrderPaymentPostgresTest.json.writeValueAsBytes(
                                    Map.of(
                                            "success",
                                            true,
                                            "data",
                                            Map.of(
                                                    "actorId",
                                                    exchange.getRequestHeaders()
                                                            .getFirst("Authorization")
                                                            .substring(7),
                                                    "tenantId",
                                                    OrderPaymentPostgresTest.tenant,
                                                    "branchId",
                                                    OrderPaymentPostgresTest.branch,
                                                    "shiftId",
                                                    input.path("shiftId").asText(),
                                                    "decision",
                                                    decision)));
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(body);
                    }
                });
        providers.createContext(
                "/internal/cashflow/branch-devices",
                exchange -> {
                    var tenant = OrderPaymentPostgresTest.tenant;
                    var branch = OrderPaymentPostgresTest.branch;
                    byte[] body =
                            OrderPaymentPostgresTest.json.writeValueAsBytes(
                                    Map.of(
                                            "success",
                                            true,
                                            "data",
                                            !tenant.toString().equals(exchange.getRequestHeaders().getFirst("X-Tenant-Id"))
                                                    ? List.of()
                                                    : List.of(
                                                    Map.of(
                                                            "tenantId",
                                                            tenant,
                                                            "branchId",
                                                            branch,
                                                            "deviceId",
                                                            FIRST,
                                                            "label",
                                                            "Desk",
                                                            "deviceType",
                                                            "POS",
                                                            "status",
                                                            "ACTIVE"),
                                                    Map.of(
                                                            "tenantId",
                                                            tenant,
                                                            "branchId",
                                                            branch,
                                                            "deviceId",
                                                            SECOND,
                                                            "label",
                                                            "Other",
                                                            "deviceType",
                                                            "POS",
                                                            "status",
                                                            "REVOKED"))));
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(body);
                    }
                });
        providers.start();
        OrderPaymentPostgresTest.startWithCounterProviders(
                "http://127.0.0.1:" + providers.getAddress().getPort(),
                "spring.profiles.active=test",
                "cashflow.demo-digest.smtp-port=2525",
                "cashflow.demo-digest.scope=" + OrderPaymentPostgresTest.tenant + ":"
                        + OrderPaymentPostgresTest.branch + ":" + ACTOR);
        OrderPaymentPostgresTest.root.execute(
                "GRANT SELECT,INSERT ON "
                        + OrderPaymentPostgresTest.schema
                        + ".cashbook_attachments,"
                        + OrderPaymentPostgresTest.schema
                        + ".shift_policy_revisions TO "
                        + OrderPaymentPostgresTest.role);
    }

    @BeforeEach
    void clear() {
        new OrderPaymentPostgresTest().clear();
        OrderPaymentPostgresTest.root.execute(
                "TRUNCATE " + OrderPaymentPostgresTest.schema + ".shift_policy_revisions CASCADE");
    }

    @AfterAll
    static void stop() {
        providers.stop(0);
        OrderPaymentPostgresTest.stop();
    }

    private static CashbookApi.Manual manual(String fund, String direction, String amount) {
        return new CashbookApi.Manual(
                UUID.randomUUID(),
                fund,
                direction,
                new BigDecimal(amount),
                "Electricity",
                null,
                null,
                null);
    }

    private static CashbookApi.Manual copy(
            CashbookApi.Manual m, String category, UUID shift, CashbookApi.Image image) {
        return new CashbookApi.Manual(
                m.operationId(),
                m.fund(),
                m.direction(),
                m.amount(),
                category,
                m.note(),
                shift,
                image);
    }

    private static HttpResponse<byte[]> request(
            String path, String method, Object body, String role, UUID tenant, UUID branch)
            throws Exception {
        var builder =
                HttpRequest.newBuilder(
                                URI.create(
                                        OrderPaymentPostgresTest.base + "/api/v1/cashbook" + path))
                        .timeout(Duration.ofSeconds(15))
                        .header("X-Internal-Secret", OrderPaymentPostgresTest.secret)
                        .header("X-Tenant-Id", tenant.toString())
                        .header("X-Branch-Id", branch.toString())
                        .header("X-User-Id", ACTOR.toString())
                        .header("X-User-Role", role);
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json")
                    .method(
                            method,
                            HttpRequest.BodyPublishers.ofString(
                                    OrderPaymentPostgresTest.json.writeValueAsString(body)));
        }
        return OrderPaymentPostgresTest.client.send(
                builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<byte[]> request(String path, String method, Object body)
            throws Exception {
        return request(
                path,
                method,
                body,
                "OWNER",
                OrderPaymentPostgresTest.tenant,
                OrderPaymentPostgresTest.branch);
    }

    private static JsonNode data(HttpResponse<byte[]> response) throws Exception {
        assertThat(response.statusCode())
                .as(new String(response.body(), StandardCharsets.UTF_8))
                .isEqualTo(200);
        return OrderPaymentPostgresTest.json.readTree(response.body()).path("data");
    }

    private int deliver(UUID branch, UUID receipt, UUID event, UUID shift, String fund)
            throws Exception {
        var payload =
                new ReceiptExpenseService.DrawerExpense(
                        2,
                        event,
                        OrderPaymentPostgresTest.tenant,
                        branch,
                        receipt,
                        fund,
                        BigDecimal.TEN,
                        shift);
        var req =
                HttpRequest.newBuilder(
                                URI.create(
                                        OrderPaymentPostgresTest.base
                                                + "/internal/cashflow/receipt-drawer"))
                        .header("Content-Type", "application/json")
                        .header(
                                "X-Inventory-Secret",
                                OrderPaymentPostgresTest.app
                                        .getEnvironment()
                                        .getRequiredProperty("cashflow.inventory-secret"))
                        .POST(
                                HttpRequest.BodyPublishers.ofString(
                                        OrderPaymentPostgresTest.json.writeValueAsString(payload)))
                        .build();
        return OrderPaymentPostgresTest.client
                .send(req, HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    @Test
    void receiptDrawerDeliveryAndReplayAfterClose() throws Exception {
        var tenant = OrderPaymentPostgresTest.tenant;
        var branch = OrderPaymentPostgresTest.branch;
        var shift =
                OrderPaymentPostgresTest.service
                        .openShift(tenant, branch, ACTOR, BigDecimal.TEN)
                        .shiftId();
        var receipt = UUID.randomUUID();
        var event = UUID.randomUUID();
        assertThat(deliver(branch, receipt, event, shift, "CASH")).isEqualTo(200);
        assertThat(deliver(branch, receipt, event, UUID.randomUUID(), "CASH")).isEqualTo(409);
        assertThat(deliver(branch, receipt, UUID.randomUUID(), shift, "CASH")).isEqualTo(409);
        OrderPaymentPostgresTest.service.closeShift(tenant, branch, shift, ACTOR, BigDecimal.ZERO);
        assertThat(deliver(branch, receipt, event, shift, "CASH")).isEqualTo(200);
        assertThat(deliver(branch, UUID.randomUUID(), UUID.randomUUID(), shift, "CASH"))
                .isEqualTo(409);
        assertThat(
                        OrderPaymentPostgresTest.root.queryForObject(
                                "SELECT sum(amount) FROM "
                                        + OrderPaymentPostgresTest.schema
                                        + ".cashbook_entries WHERE shift_id=? AND direction='OUT'",
                                BigDecimal.class,
                                shift))
                .isEqualByComparingTo("10");
    }

    @Test
    void receiptDrawerRejectsForeignAndNonCash() throws Exception {
        var branch = OrderPaymentPostgresTest.branch;
        var shift =
                OrderPaymentPostgresTest.service
                        .openShift(OrderPaymentPostgresTest.tenant, branch, ACTOR, BigDecimal.ZERO)
                        .shiftId();
        assertThat(deliver(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), shift, "CASH"))
                .isEqualTo(409);
        assertThat(deliver(branch, UUID.randomUUID(), UUID.randomUUID(), shift, "BANK"))
                .isEqualTo(400);
        assertThat(deliver(branch, UUID.randomUUID(), UUID.randomUUID(), null, "CASH"))
                .isEqualTo(400);
    }

    private static final AtomicBoolean BLOCK_CLOSE = new AtomicBoolean();

    private static HttpResponse<byte[]> counter(String token, Object input) throws Exception {
        return counter(token, input, "");
    }

    private static HttpResponse<byte[]> counter(String token, Object input, String suffix)
            throws Exception {
        return counter(token, input, suffix, OrderPaymentPostgresTest.tenant);
    }

    private static HttpResponse<byte[]> counter(String token, Object input, String suffix, UUID tenant)
            throws Exception {
        var builder =
                HttpRequest.newBuilder(
                                URI.create(
                                        OrderPaymentPostgresTest.base
                                                + "/api/v1/cashbook/counter"
                                                + suffix))
                        .timeout(Duration.ofSeconds(10))
                        .header("Authorization", "Bearer " + token)
                        .header("X-Internal-Secret", OrderPaymentPostgresTest.secret)
                        .header("X-Tenant-Id", tenant.toString())
                        .header("X-Branch-Id", OrderPaymentPostgresTest.branch.toString())
                        .header("X-User-Id", ACTOR.toString())
                        .header("X-User-Role", "CASHIER");
        if (input != null) {
            builder.header("Content-Type", "application/json")
                    .POST(
                            HttpRequest.BodyPublishers.ofString(
                                    OrderPaymentPostgresTest.json.writeValueAsString(input)));
        }
        return OrderPaymentPostgresTest.client.send(
                builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void counterOpeningPinsBranchPolicyAndResumesAtConfirmedPhase() throws Exception {
        var id = UUID.randomUUID();
        var a = Map.of("operationId", id, "amount", "10000");
        assertThat(counter("first", a).statusCode()).isEqualTo(409);
        assertThat(request("/counter", "GET", null).statusCode()).isEqualTo(403);
        var policyId = UUID.randomUUID();
        data(request(POLICY, "POST", policy(policyId, "55")));
        LOSE_ACK.set(true);
        assertThat(counter("first", a).statusCode()).isEqualTo(503);
        assertThat(data(counter("first", null)).path("status").asText()).isEqualTo("PREPARED");
        assertThat(data(counter("first", a)).path("status").asText()).isEqualTo("OPEN");
        assertThat(data(counter("first", a)).path("shiftId").asText()).isEqualTo(id.toString());
        assertThat(
                        counter("first", Map.of("operationId", UUID.randomUUID(), "amount", "0"))
                                .statusCode())
                .isEqualTo(409);
        data(
                request(
                        POLICY,
                        "POST",
                        Map.of(
                                "operationId",
                                UUID.randomUUID(),
                                "previousRevision",
                                policyId,
                                "blind",
                                false,
                                "threshold",
                                "0")));
        var other = Map.of("operationId", UUID.randomUUID(), "amount", "200");
        assertThat(data(counter("second", other)).path("deviceId").asText())
                .isEqualTo(SECOND.toString());
        assertThat(data(counter("second", null, "/closing")).path("expectedCash").asText())
                .isEqualTo("200");
        assertThat(data(counter("first", null, "/closing")).path("blind").asBoolean()).isTrue();
        assertThat(
                        OrderPaymentPostgresTest.root.queryForObject(
                                "SELECT policy_revision FROM "
                                        + OrderPaymentPostgresTest.schema
                                        + ".cash_shifts WHERE shift_id=?",
                                UUID.class,
                                id))
                .isEqualTo(policyId);
        var m = copy(manual("CASH", "OUT", "250"), "Rent", id, null);
        data(request("/manual", "POST", m));
        var totals = totals(OrderPaymentPostgresTest.tenant, OrderPaymentPostgresTest.branch, id);
        assertThat(totals.opening().add(totals.income()).subtract(totals.expense()))
                .isEqualByComparingTo("9750");
        assertThatThrownBy(
                        () ->
                                OrderPaymentPostgresTest.service.closeShift(
                                        OrderPaymentPostgresTest.tenant,
                                        OrderPaymentPostgresTest.branch,
                                        id,
                                        ACTOR,
                                        BigDecimal.ZERO))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void closeUsesPostedDrawerBlocksUnpaidAndLocksAgainstEdits() throws Exception {
        data(request(POLICY, "POST", policy(UUID.randomUUID(), "55")));
        var id = UUID.randomUUID();
        data(counter("first", Map.of("operationId", id, "amount", "10000")));
        data(request("/manual", "POST", copy(manual("CASH", "OUT", "250"), "Rent", id, null)));
        var count = Map.of("shiftId", id, "counted", "9750");
        assertThat(data(counter("first", null)).has("expected")).isFalse();
        assertThat(counter("second", count, "/close").statusCode()).isEqualTo(409);
        var preview = data(counter("first", null, "/closing"));
        assertThat(preview.path("blind").asBoolean()).isTrue();
        assertThat(
                        preview.path("expectedCash").isNull()
                                || preview.path("expectedCash").isMissingNode())
                .isTrue();
        BLOCK_CLOSE.set(true);
        try {
            assertThat(counter("first", count, "/close").statusCode()).isEqualTo(409);
        } finally {
            BLOCK_CLOSE.set(false);
        }
        assertThat(data(counter("first", null)).path("status").asText()).isEqualTo("OPEN");
        var locked = data(counter("first", count, "/close"));
        assertThat(locked.path("status").asText()).isEqualTo("LOCKED");
        assertThat(locked.path("statement").path("dineInOrders").asInt()).isEqualTo(1);
        assertThat(locked.path("statement").path("takeawayOrders").asInt()).isEqualTo(2);
        var mapper = OrderPaymentPostgresTest.json;
        var legacy = mapper.createObjectNode();
        legacy.setAll((tools.jackson.databind.node.ObjectNode) locked.path("statement"));
        legacy.remove("dineInOrders");
        legacy.remove("takeawayOrders");
        var restored = mapper.treeToValue(legacy, Settlement.Statement.class);
        var serialized = mapper.readTree(mapper.writeValueAsBytes(restored));
        assertThat(serialized.has("dineInOrders")).isFalse();
        assertThat(serialized.has("takeawayOrders")).isFalse();
        assertThat(serialized).isEqualTo(legacy);
        assertThat(locked.path("statement").path("expected").asText()).isEqualTo("9750");
        assertThat(data(counter("first", count, "/close"))).isEqualTo(locked);
        assertThat(data(counter("first", null, "/reports")).get(0)).isEqualTo(locked);
        assertThat(data(counter("second", null, "/reports")).size()).isZero();
        assertThat(counter("first", Map.of("shiftId", id, "counted", "0"), "/close").statusCode())
                .isEqualTo(409);
        assertThat(data(counter("first", null)).path("suggestedCash").asText()).isEqualTo("9750");
        var next = UUID.randomUUID();
        assertThat(counter("first", Map.of("operationId", next, "amount", "0")).statusCode())
                .isEqualTo(409);
        data(counter("first", Map.of("operationId", next, "amount", "9750")));
        assertThat(
                        counter("first", Map.of("shiftId", next, "counted", "9806"), "/close")
                                .statusCode())
                .isEqualTo(409);
        var review =
                data(
                        counter(
                                "first",
                                Map.of("shiftId", next, "counted", "9806", "note", "Counted twice"),
                                "/close"));
        assertThat(review.path("status").asText()).isEqualTo("VARIANCE_REVIEW");
    }

    private static HttpResponse<byte[]> intervene(UUID actor, String path, Object body)
            throws Exception {
        return intervene(actor, path, body, OrderPaymentPostgresTest.tenant);
    }

    private static HttpResponse<byte[]> intervene(UUID actor, String path, Object body, UUID tenant)
            throws Exception {
        var request =
                HttpRequest.newBuilder(
                                URI.create(
                                        OrderPaymentPostgresTest.base
                                                + "/api/v1/cashbook/branch-shifts/"
                                                + path))
                        .timeout(Duration.ofSeconds(10))
                        .header("Authorization", "Bearer " + actor)
                        .header("X-Internal-Secret", OrderPaymentPostgresTest.secret)
                        .header("X-Tenant-Id", tenant.toString())
                        .header("X-Branch-Id", OrderPaymentPostgresTest.branch.toString())
                        .header("X-User-Id", actor.toString())
                        .header("X-User-Role", "MANAGER")
                        .header("Content-Type", "application/json")
                        .POST(
                                HttpRequest.BodyPublishers.ofString(
                                        OrderPaymentPostgresTest.json.writeValueAsString(body)))
                        .build();
        return OrderPaymentPostgresTest.client.send(
                request, HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void independentPinApprovalLocksOriginalCountAfterSubstituteClose() throws Exception {
        var id = UUID.randomUUID();
        data(request(POLICY, "POST", policy(UUID.randomUUID(), "0")));
        data(counter("first", Map.of("operationId", id, "amount", "100")));
        var closer = UUID.randomUUID();
        var reviewer = UUID.randomUUID();
        var foreign = UUID.randomUUID();
        var branch = OrderPaymentPostgresTest.branch;
        assertThat(data(request("/branch-shifts", "GET", null, "OWNER", foreign, branch)).size()).isZero();
        assertThat(data(request("/order-counters", "GET", null, "WAITER", foreign, branch)).size()).isZero();
        for (String suffix : List.of("", "/reports", "/closing")) {
            assertThat(counter("first", null, suffix, foreign).statusCode()).as(suffix).isEqualTo(403);
        }
        assertThat(counter("first", Map.of("operationId", id, "amount", "100"), "", foreign).statusCode())
                .isEqualTo(403);
        assertThat(counter("first", Map.of("shiftId", id, "counted", "100"), "/close", foreign).statusCode())
                .isEqualTo(403);
        var force = Map.of("shiftId", id, "counted", "90", "reason", "Absent", "pin", "1234");
        assertThat(intervene(closer, "force-close", force, foreign).statusCode()).isEqualTo(403);
        assertThat(
                        intervene(
                                        closer,
                                        "force-close",
                                        Map.of(
                                                "shiftId", id, "counted", "90", "reason", "Absent",
                                                "pin", "9999"))
                                .statusCode())
                .isEqualTo(403);
        var pending =
                data(
                        intervene(
                                closer,
                                "force-close",
                                Map.of(
                                        "shiftId", id, "counted", "90", "reason", "Absent", "pin",
                                        "1234")));
        assertThat(pending.path("status").asText()).isEqualTo("VARIANCE_REVIEW");
        assertThat(pending.path("statement").path("openedBy").asText()).isEqualTo(ACTOR.toString());
        assertThat(pending.path("statement").path("closedBy").asText())
                .isEqualTo(closer.toString());
        var decision = Map.of("shiftId", id, "pin", "1234", "reason", "Verified");
        assertThat(intervene(reviewer, "approve", decision, foreign).statusCode()).isEqualTo(403);
        assertThat(intervene(closer, "approve", decision).statusCode()).isEqualTo(409);
        var approved = data(intervene(reviewer, "approve", decision));
        assertThat(approved.path("status").asText()).isEqualTo("LOCKED");
        assertThat(approved.path("statement")).isEqualTo(pending.path("statement"));
        assertThat(data(intervene(reviewer, "approve", decision))).isEqualTo(approved);
        assertThat(data(request("/branch-shifts", "GET", null)).get(0).path("approvedBy").asText())
                .isEqualTo(reviewer.toString());
        assertThat(data(counter("first", null)).path("suggestedCash").asText()).isEqualTo("90");
    }

    @Test
    void waiterSeesOnlyShiftAndLabelOfOpenActiveCounter() throws Exception {
        data(request(POLICY, "POST", policy(UUID.randomUUID(), "55")));
        var first = UUID.randomUUID();
        data(counter("first", Map.of("operationId", first, "amount", "10000")));
        data(counter("second", Map.of("operationId", UUID.randomUUID(), "amount", "30000")));
        var choices =
                data(
                        request(
                                "/order-counters",
                                "GET",
                                null,
                                "WAITER",
                                OrderPaymentPostgresTest.tenant,
                                OrderPaymentPostgresTest.branch));
        assertThat(choices.size()).isEqualTo(1);
        assertThat(choices.get(0).size()).isEqualTo(2);
        assertThat(choices.get(0).path("shiftId").asText()).isEqualTo(first.toString());
        assertThat(choices.get(0).path("label").asText()).isEqualTo("Desk");
        assertThat(
                        request(
                                        "/branch-shifts",
                                        "GET",
                                        null,
                                        "WAITER",
                                        OrderPaymentPostgresTest.tenant,
                                        OrderPaymentPostgresTest.branch)
                                .statusCode())
                .isEqualTo(403);
    }

    @Test
    void manualReversalIsWholeOnceInTodaysDrawerWithoutChangingLockedStatement() throws Exception {
        data(request(POLICY, "POST", policy(UUID.randomUUID(), "0")));
        var old = UUID.randomUUID();
        data(counter("first", Map.of("operationId", old, "amount", "10000")));
        var expense =
                data(
                        request(
                                "/manual",
                                "POST",
                                copy(manual("CASH", "OUT", "250"), "Rent", old, null)));
        var path = "/entries/" + expense.path("entryId").asText() + "/reversal";
        assertThat(data(request(path, "GET", null)).path("eligible").asBoolean()).isFalse();
        var report = data(counter("first", Map.of("shiftId", old, "counted", "9750"), "/close"));
        assertThat(data(request(path, "GET", null)).path("eligible").asBoolean()).isTrue();
        var next = UUID.randomUUID();
        data(counter("first", Map.of("operationId", next, "amount", "9750")));
        var op = UUID.randomUUID();
        var body = Map.of("operationId", op, "reason", "Duplicate rent", "shiftId", next);
        var foreign = UUID.randomUUID();
        var branch = OrderPaymentPostgresTest.branch;
        String original = "/entries/" + expense.path("entryId").asText();
        for (String target : List.of(original, path)) {
            assertThat(request(target, "GET", null, "OWNER", foreign, branch).statusCode()).isEqualTo(404);
        }
        assertThat(request(path, "POST", body, "OWNER", foreign, branch).statusCode()).isEqualTo(404);
        assertThat(data(request("/entries", "GET", null, "OWNER", foreign, branch)).path("items").size()).isZero();
        assertThat(data(request("/categories", "GET", null, "OWNER", foreign, branch)).toString())
                .doesNotContain("Rent");
        assertThat(data(request(path, "GET", null)).path("eligible").asBoolean()).isTrue();
        assertThat(
                        request(
                                        path,
                                        "POST",
                                        body,
                                        "CASHIER",
                                        OrderPaymentPostgresTest.tenant,
                                        OrderPaymentPostgresTest.branch)
                                .statusCode())
                .isEqualTo(403);
        assertThat(
                        request(
                                        path,
                                        "POST",
                                        body,
                                        "MANAGER",
                                        OrderPaymentPostgresTest.tenant,
                                        UUID.randomUUID())
                                .statusCode())
                .isEqualTo(404);
        assertThat(
                        request(path, "POST", Map.of("operationId", op, "reason", "Duplicate rent"))
                                .statusCode())
                .isEqualTo(409);
        assertThat(
                        request(
                                        path,
                                        "POST",
                                        Map.of("operationId", op, "reason", " ", "shiftId", next))
                                .statusCode())
                .isEqualTo(400);
        var reversal = data(request(path, "POST", body));
        assertThat(data(request(path, "POST", body))).isEqualTo(reversal);
        assertThat(reversal.path("direction").asText()).isEqualTo("IN");
        assertThat(reversal.path("amount").asText()).isEqualTo("250");
        assertThat(reversal.path("shiftId").asText()).isEqualTo(next.toString());
        assertThat(
                        request(
                                        path,
                                        "POST",
                                        Map.of(
                                                "operationId",
                                                UUID.randomUUID(),
                                                "reason",
                                                "Again",
                                                "shiftId",
                                                next))
                                .statusCode())
                .isEqualTo(409);
        assertThat(data(request(path, "GET", null)).path("reversalId").asText())
                .isEqualTo(reversal.path("entryId").asText());
        var back = "/entries/" + reversal.path("entryId").asText() + "/reversal";
        assertThat(data(request(back, "GET", null)).path("originalId").asText())
                .isEqualTo(expense.path("entryId").asText());
        assertThat(request(back, "POST", body).statusCode()).isEqualTo(409);
        assertThat(data(counter("first", null, "/reports")).get(0)).isEqualTo(report);
        assertThat(
                        data(counter(
                                        "first",
                                        Map.of("shiftId", next, "counted", "10000"),
                                        "/close"))
                                .path("status")
                                .asText())
                .isEqualTo("LOCKED");
    }

    private static final String POLICY = "/shift-policy";

    private static Map<String, Object> policy(UUID id, String threshold) {
        return Map.of("operationId", id, "threshold", threshold, "blind", true);
    }

    @Test
    void shiftPolicyRequiresBothSettingsAndAuthorizedActor() throws Exception {
        assertThat(data(request(POLICY, "GET", null)).size()).isZero();
        var id = UUID.randomUUID();
        assertThat(
                        request(POLICY, "POST", Map.of("operationId", id, "threshold", "0"))
                                .statusCode())
                .isEqualTo(400);
        assertThat(request(POLICY, "POST", Map.of("operationId", id, "blind", false)).statusCode())
                .isEqualTo(400);
        for (String invalid : List.of("-1", "1.5", "1e6", "")) {
            assertThat(request(POLICY, "POST", policy(id, invalid)).statusCode()).isEqualTo(400);
        }
        assertThat(
                        request(
                                        POLICY,
                                        "POST",
                                        policy(id, "0"),
                                        "CASHIER",
                                        OrderPaymentPostgresTest.tenant,
                                        OrderPaymentPostgresTest.branch)
                                .statusCode())
                .isEqualTo(403);
        assertThat(
                        data(request(
                                        POLICY,
                                        "POST",
                                        policy(id, "0"),
                                        "MANAGER",
                                        OrderPaymentPostgresTest.tenant,
                                        OrderPaymentPostgresTest.branch))
                                .path("threshold")
                                .asText())
                .isEqualTo("0");
    }

    @Test
    void shiftPolicyIsBranchAndTenantScoped() throws Exception {
        var id = UUID.randomUUID();
        data(request(POLICY, "POST", policy(id, "10")));
        var tenant = OrderPaymentPostgresTest.tenant;
        var branch = OrderPaymentPostgresTest.branch;
        var foreign = UUID.randomUUID();
        String digest = "/owner-digest";
        var setting = Map.of("daily", false, "alerts", false, "time", "23:45");
        assertThat(data(request(digest, "POST", setting)).path("time").asText()).isEqualTo("23:45");
        assertThat(request(digest, "GET", null, "OWNER", foreign, branch).statusCode()).isEqualTo(403);
        assertThat(request(digest, "POST", setting, "OWNER", foreign, branch).statusCode()).isEqualTo(403);
        assertThat(data(request(digest, "GET", null)).path("time").asText()).isEqualTo("23:45");
        assertThat(data(request(POLICY, "GET", null, "OWNER", tenant, UUID.randomUUID())).size())
                .isZero();
        assertThat(data(request(POLICY, "GET", null, "OWNER", UUID.randomUUID(), branch)).size())
                .isZero();
        assertThat(
                        request(
                                        POLICY,
                                        "POST",
                                        policy(id, "10"),
                                        "OWNER",
                                        tenant,
                                        UUID.randomUUID())
                                .statusCode())
                .isEqualTo(409);
    }

    @Test
    void shiftPolicyRetryNeverRevertsLaterRevision() throws Exception {
        var id = UUID.randomUUID();
        var original = policy(id, "9007199254740993");
        var first = data(request(POLICY, "POST", original));
        assertThat(first.path("threshold").asText()).isEqualTo("9007199254740993");
        var next =
                Map.of(
                        "operationId",
                        UUID.randomUUID(),
                        "previousRevision",
                        id,
                        "threshold",
                        "20",
                        "blind",
                        false);
        var latest = data(request(POLICY, "POST", next));
        assertThat(data(request(POLICY, "POST", original))).isEqualTo(first);
        assertThat(request(POLICY, "POST", policy(id, "1")).statusCode()).isEqualTo(409);
        assertThat(data(request(POLICY, "GET", null)).get(0)).isEqualTo(latest);
        assertThat(latest.path("blind").asBoolean()).isFalse();
    }

    @Test
    void shiftPolicyConcurrentFirstWritersHaveOneWinner() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a =
                    pool.submit(
                            () ->
                                    request(POLICY, "POST", policy(UUID.randomUUID(), "40"))
                                            .statusCode());
            var b =
                    pool.submit(
                            () ->
                                    request(POLICY, "POST", policy(UUID.randomUUID(), "60"))
                                            .statusCode());
            assertThat(List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(data(request(POLICY, "GET", null)).size()).isOne();
    }

    private static CashbookApi.Image image() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return new CashbookApi.Image("image/png", bytes.toByteArray());
    }

    @Test
    void manualAndCommittedAutoMovementsHaveSeparateFundsAndExactBalances() throws Exception {
        data(request("/manual", "POST", manual("CASH", "IN", "200000")));
        data(request("/manual", "POST", manual("CASH", "OUT", "50000")));
        data(request("/manual", "POST", manual("BANK", "IN", "70000")));
        assertThat(
                        OrderPaymentPostgresTest.post(
                                        OrderPaymentPostgresTest.payment("CASH", "40000"))
                                .statusCode())
                .isEqualTo(200);
        var page = data(request("/entries", "GET", null));
        assertThat(page.path("total").asLong()).isEqualTo(4);
        assertThat(new BigDecimal(page.at("/balances/cash").asText()))
                .isEqualByComparingTo("190000");
        assertThat(new BigDecimal(page.at("/balances/bank").asText()))
                .isEqualByComparingTo("70000");
        assertThat(new BigDecimal(page.at("/opening/cash").asText())).isZero();
        for (var row : page.path("items")) {
            assertThat(row.path("editable").asBoolean()).isFalse();
        }
    }

    @Test
    void categoriesDateFundAndPaginationUseHalfOpenPeriodWithoutLosingOverallBalances()
            throws Exception {
        var before = Instant.now().minusSeconds(2);
        data(request("/manual", "POST", manual("CASH", "IN", "100")));
        data(request("/manual", "POST", copy(manual("BANK", "OUT", "20"), "Rent", null, null)));
        var page =
                data(
                        request(
                                "/entries?fund=CASH&category=Electricity&page=0&size=1&from="
                                        + before
                                        + "&until="
                                        + Instant.now().plusSeconds(2),
                                "GET",
                                null));
        assertThat(page.path("total").asLong()).isEqualTo(1);
        assertThat(page.path("items").size()).isEqualTo(1);
        assertThat(new BigDecimal(page.at("/balances/bank").asText())).isEqualByComparingTo("-20");
        assertThat(new BigDecimal(page.at("/opening/cash").asText())).isZero();
        assertThat(new BigDecimal(page.at("/closing/cash").asText())).isEqualByComparingTo("100");
        assertThat(data(request("/categories", "GET", null)).toString())
                .contains("Electricity", "Rent");
        var empty = data(request("/entries?until=" + before, "GET", null));
        assertThat(empty.path("total").asLong()).isZero();
        assertThat(new BigDecimal(empty.at("/closing/cash").asText())).isZero();
    }

    @Test
    void missingCategoryFractionalMoneyAndUnknownFieldsNeverCreateEntries() throws Exception {
        for (var m :
                List.of(
                        copy(manual("CASH", "OUT", "1"), " ", null, null),
                        manual("CASH", "OUT", "0"),
                        manual("CASH", "IN", "1.5"),
                        manual("CASH", "IN", "100000000000000"))) {
            assertThat(request("/manual", "POST", m).statusCode()).isEqualTo(400);
        }
        var node = OrderPaymentPostgresTest.json.valueToTree(manual("BANK", "IN", "1"));
        var unknown =
                OrderPaymentPostgresTest.json.readValue(
                        node.toString(), new TypeReference<Map<String, Object>>() {});
        unknown.put("tenantId", UUID.randomUUID().toString());
        assertThat(request("/manual", "POST", unknown).statusCode()).isEqualTo(400);
        assertThat(OrderPaymentPostgresTest.count("cashbook_entries")).isZero();
    }

    @Test
    void privateReceiptImageReturnsExactBytesOnlyToVerifiedScopedManagement() throws Exception {
        var image = image();
        long id =
                data(request(
                                "/manual",
                                "POST",
                                copy(manual("CASH", "OUT", "15000"), "Rent", null, image)))
                        .path("entryId")
                        .asLong();
        var download = request("/entries/" + id + "/attachment", "GET", null);
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).isEqualTo(image.content());
        assertThat(download.headers().firstValue("cache-control")).contains("no-store");
        assertThat(download.headers().firstValue("content-type")).contains("image/png");
        assertThat(download.headers().firstValue("x-content-type-options")).contains("nosniff");
        assertThat(
                        request(
                                        "/entries/" + id + "/attachment",
                                        "GET",
                                        null,
                                        "CASHIER",
                                        OrderPaymentPostgresTest.tenant,
                                        OrderPaymentPostgresTest.branch)
                                .statusCode())
                .isEqualTo(403);
        assertThat(
                        request(
                                        "/entries/" + id + "/attachment",
                                        "GET",
                                        null,
                                        "OWNER",
                                        UUID.randomUUID(),
                                        OrderPaymentPostgresTest.branch)
                                .statusCode())
                .isEqualTo(404);
        assertThat(
                        request(
                                        "/entries/" + id + "/attachment",
                                        "GET",
                                        null,
                                        "MANAGER",
                                        OrderPaymentPostgresTest.tenant,
                                        UUID.randomUUID())
                                .statusCode())
                .isEqualTo(404);
    }

    @Test
    void exactAndConcurrentRetryCreateOneImmutableBusinessEffect() throws Exception {
        var m = manual("CASH", "IN", "50000");
        try (var executor = Executors.newFixedThreadPool(4)) {
            var pending = new ArrayList<Future<Integer>>();
            for (int n = 0; n < 4; n++) {
                pending.add(executor.submit(() -> request("/manual", "POST", m).statusCode()));
            }
            for (var response : pending) {
                assertThat(response.get(20, TimeUnit.SECONDS)).isEqualTo(200);
            }
        }
        assertThat(OrderPaymentPostgresTest.count("cashbook_entries")).isEqualTo(1);
        assertThat(request("/manual", "POST", copy(m, "Other", null, null)).statusCode())
                .isEqualTo(409);
        assertThat(OrderPaymentPostgresTest.count("cashbook_entries")).isEqualTo(1);
    }

    @Test
    void changedBranchCannotReplayOrDiscloseAnExistingOperation() throws Exception {
        var m = manual("BANK", "IN", "50000");
        long id = data(request("/manual", "POST", m)).path("entryId").asLong();
        var branch = UUID.randomUUID();
        assertThat(
                        request(
                                        "/manual",
                                        "POST",
                                        m,
                                        "OWNER",
                                        OrderPaymentPostgresTest.tenant,
                                        branch)
                                .statusCode())
                .isEqualTo(409);
        assertThat(
                        request(
                                        "/entries/" + id,
                                        "GET",
                                        null,
                                        "OWNER",
                                        OrderPaymentPostgresTest.tenant,
                                        branch)
                                .statusCode())
                .isEqualTo(404);
        assertThat(
                        data(request("/entries", "GET", null, "OWNER", UUID.randomUUID(), branch))
                                .path("total")
                                .asLong())
                .isZero();
        assertThat(OrderPaymentPostgresTest.count("cashbook_entries")).isEqualTo(1);
        var foreign = UUID.randomUUID();
        var other = data(request("/manual", "POST", m, "OWNER", foreign, OrderPaymentPostgresTest.branch));
        assertThat(other.path("entryId").asLong()).isPositive().isNotEqualTo(id);
        assertThat(request("/entries/" + id, "GET", null, "OWNER", foreign, OrderPaymentPostgresTest.branch)
                .statusCode()).isEqualTo(404);
    }

    @Test
    void rawHeadersUnsupportedRolesAndDuplicateScopeCannotAccessCashbook() throws Exception {
        for (String role :
                List.of("CASHIER", "WAITER", "KEEPER", "KITCHEN", "SUPER_ADMIN", "SYSTEM")) {
            assertThat(
                            request(
                                            "/entries",
                                            "GET",
                                            null,
                                            role,
                                            OrderPaymentPostgresTest.tenant,
                                            OrderPaymentPostgresTest.branch)
                                    .statusCode())
                    .isEqualTo(403);
            assertThat(
                            request(
                                            "/manual",
                                            "POST",
                                            manual("CASH", "IN", "1"),
                                            role,
                                            OrderPaymentPostgresTest.tenant,
                                            OrderPaymentPostgresTest.branch)
                                    .statusCode())
                    .isEqualTo(403);
        }
        var raw =
                HttpRequest.newBuilder(
                                URI.create(
                                        OrderPaymentPostgresTest.base + "/api/v1/cashbook/entries"))
                        .header("X-Tenant-Id", OrderPaymentPostgresTest.tenant.toString())
                        .header("X-Branch-Id", OrderPaymentPostgresTest.branch.toString())
                        .GET()
                        .build();
        assertThat(
                        OrderPaymentPostgresTest.client
                                .send(raw, HttpResponse.BodyHandlers.ofByteArray())
                                .statusCode())
                .isEqualTo(401);
        var duplicate =
                HttpRequest.newBuilder(
                                URI.create(
                                        OrderPaymentPostgresTest.base + "/api/v1/cashbook/entries"))
                        .header("X-Internal-Secret", OrderPaymentPostgresTest.secret)
                        .header("X-User-Id", ACTOR.toString())
                        .header("X-User-Role", "OWNER")
                        .header("X-Tenant-Id", OrderPaymentPostgresTest.tenant.toString())
                        .header("X-Branch-Id", OrderPaymentPostgresTest.branch.toString())
                        .header("X-Branch-Id", UUID.randomUUID().toString())
                        .GET()
                        .build();
        assertThat(
                        OrderPaymentPostgresTest.client
                                .send(duplicate, HttpResponse.BodyHandlers.ofByteArray())
                                .statusCode())
                .isEqualTo(403);
        assertThat(OrderPaymentPostgresTest.count("cashbook_entries")).isZero();
    }

    @Test
    void cashMovementInAnOpenShiftRequiresExplicitScopedShiftAndAffectsExpectedCash()
            throws Exception {
        var shift =
                OrderPaymentPostgresTest.service.openShift(
                        OrderPaymentPostgresTest.tenant,
                        OrderPaymentPostgresTest.branch,
                        ACTOR,
                        BigDecimal.valueOf(100000));
        var tenant = OrderPaymentPostgresTest.tenant;
        var branch = OrderPaymentPostgresTest.branch;
        var id = shift.shiftId();
        var empty = totals(tenant, branch, id);
        assertThat(empty.opening()).isEqualByComparingTo("100000");
        assertThat(empty.income()).isZero();
        assertThat(empty.expense()).isZero();
        var m = manual("CASH", "OUT", "5000");
        assertThat(request("/manual", "POST", m).statusCode()).isEqualTo(409);
        assertThat(
                        request("/manual", "POST", copy(m, "Rent", UUID.randomUUID(), null))
                                .statusCode())
                .isEqualTo(409);
        data(request("/manual", "POST", copy(m, "Rent", shift.shiftId(), null)));
        assertThat(
                        OrderPaymentPostgresTest.root.queryForObject(
                                "SELECT sum(amount) FROM "
                                        + OrderPaymentPostgresTest.schema
                                        + ".cashbook_entries WHERE shift_id=? AND fund='CASH' AND"
                                        + " direction='OUT'",
                                BigDecimal.class,
                                shift.shiftId()))
                .isEqualByComparingTo("5000");
        data(request("/manual", "POST", manual("BANK", "IN", "20")));
        data(request("/manual", "POST", copy(manual("BANK", "OUT", "55"), "Rent", id, null)));
        data(request("/manual", "POST", copy(manual("CASH", "IN", "750"), "Sale", id, null)));
        data(request("/manual", "POST", copy(m, "Rent", id, null)));
        var payment =
                new OrderPaymentPostgresTest.Payment(
                        UUID.randomUUID(),
                        tenant,
                        branch,
                        id,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "CASH",
                        BigDecimal.valueOf(250),
                        Instant.now());
        OrderPaymentPostgresTest.receive(payment);
        OrderPaymentPostgresTest.receive(payment);
        OrderPaymentPostgresTest.receive(OrderPaymentPostgresTest.payment("CASH", "9100"));
        var actual = totals(tenant, branch, id);
        assertThat(actual.income()).isEqualByComparingTo("1000");
        assertThat(actual.expense()).isEqualByComparingTo("5000");
        assertThat(actual.opening().add(actual.income()).subtract(actual.expense()))
                .isEqualByComparingTo("96000");
        assertThatThrownBy(() -> totals(UUID.randomUUID(), branch, id))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> totals(tenant, UUID.randomUUID(), id))
                .isInstanceOf(ResponseStatusException.class);
        OrderPaymentPostgresTest.service.closeShift(
                tenant, branch, id, ACTOR, BigDecimal.valueOf(96000));
        assertThatThrownBy(() -> totals(tenant, branch, id))
                .isInstanceOf(ResponseStatusException.class);
    }

    private static CashShiftStore.DrawerTotals totals(UUID tenant, UUID branch, UUID id) {
        return OrderPaymentPostgresTest.tx.execute(
                ignored -> OrderPaymentPostgresTest.service.lockedTotals(tenant, branch, id));
    }

    @Test
    void newMovementCannotTargetClosedShiftButCommittedReplayStillSucceeds() throws Exception {
        var shift =
                OrderPaymentPostgresTest.service.openShift(
                        OrderPaymentPostgresTest.tenant,
                        OrderPaymentPostgresTest.branch,
                        ACTOR,
                        BigDecimal.ZERO);
        var m = copy(manual("CASH", "IN", "10"), "Rent", shift.shiftId(), null);
        data(request("/manual", "POST", m));
        OrderPaymentPostgresTest.service.closeShift(
                OrderPaymentPostgresTest.tenant,
                OrderPaymentPostgresTest.branch,
                shift.shiftId(),
                ACTOR,
                BigDecimal.TEN);
        data(request("/manual", "POST", m));
        assertThat(
                        request(
                                        "/manual",
                                        "POST",
                                        copy(
                                                manual("CASH", "OUT", "1"),
                                                "Rent",
                                                shift.shiftId(),
                                                null))
                                .statusCode())
                .isEqualTo(409);
        assertThat(OrderPaymentPostgresTest.count("cashbook_entries")).isEqualTo(1);
    }

    @Test
    void imageAndLedgerRowsAreAppendOnlyAndHaveNativeRls() throws Exception {
        long id =
                data(request(
                                "/manual",
                                "POST",
                                copy(manual("BANK", "IN", "10"), "Rent", null, image())))
                        .path("entryId")
                        .asLong();
        for (String table : List.of("cashbook_entries", "cashbook_attachments")) {
            assertThatThrownBy(
                            () ->
                                    OrderPaymentPostgresTest.root.update(
                                            "DELETE FROM "
                                                    + OrderPaymentPostgresTest.schema
                                                    + "."
                                                    + table
                                                    + " WHERE entry_id=?",
                                            id))
                    .hasMessageContaining("immutable");
        }
        OrderPaymentPostgresTest.tx.executeWithoutResult(
                status -> {
                    OrderPaymentPostgresTest.jdbc.queryForObject(
                            "SELECT set_config('app.tenant_id',?,true)",
                            String.class,
                            UUID.randomUUID().toString());
                    OrderPaymentPostgresTest.jdbc.queryForObject(
                            "SELECT set_config('app.branch_id',?,true)",
                            String.class,
                            OrderPaymentPostgresTest.branch.toString());
                    assertThat(
                                    OrderPaymentPostgresTest.jdbc.queryForObject(
                                            "SELECT count(*) FROM cashbook_entries", Long.class))
                            .isZero();
                    assertThat(
                                    OrderPaymentPostgresTest.jdbc.queryForObject(
                                            "SELECT count(*) FROM cashbook_attachments",
                                            Long.class))
                            .isZero();
                });
    }

    @Test
    void nonImageAndMismatchedContentTypeAreRejectedWithoutAnyPersistentEffect() throws Exception {
        var png = image();
        for (var image :
                List.of(
                        new CashbookApi.Image("image/png", new byte[] {1, 2, 3}),
                        new CashbookApi.Image("image/jpeg", png.content()),
                        new CashbookApi.Image("image/svg+xml", png.content()))) {
            assertThat(
                            request(
                                            "/manual",
                                            "POST",
                                            copy(manual("BANK", "IN", "10"), "Rent", null, image))
                                    .statusCode())
                    .isEqualTo(400);
        }
        assertThat(OrderPaymentPostgresTest.count("cashbook_entries")).isZero();
        assertThat(OrderPaymentPostgresTest.count("cashbook_attachments")).isZero();
    }

    @Test
    void attachmentFailureRollsBackManualMoneyAndSameIdentityCanRetry() throws Exception {
        var schema = OrderPaymentPostgresTest.schema;
        OrderPaymentPostgresTest.root.execute(
                "CREATE FUNCTION "
                        + schema
                        + ".qa_image_fail() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE"
                        + " EXCEPTION 'owned QA image failure'; END; $$");
        OrderPaymentPostgresTest.root.execute(
                "CREATE TRIGGER qa_image_fail BEFORE INSERT ON "
                        + schema
                        + ".cashbook_attachments FOR EACH ROW EXECUTE FUNCTION "
                        + schema
                        + ".qa_image_fail()");
        var m = copy(manual("BANK", "IN", "10"), "Rent", null, image());
        try {
            assertThat(request("/manual", "POST", m).statusCode()).isEqualTo(500);
            assertThat(OrderPaymentPostgresTest.count("cashbook_entries")).isZero();
            assertThat(OrderPaymentPostgresTest.count("cashbook_attachments")).isZero();
        } finally {
            OrderPaymentPostgresTest.root.execute(
                    "DROP TRIGGER qa_image_fail ON " + schema + ".cashbook_attachments");
            OrderPaymentPostgresTest.root.execute("DROP FUNCTION " + schema + ".qa_image_fail()");
        }
        data(request("/manual", "POST", m));
        assertThat(OrderPaymentPostgresTest.count("cashbook_entries")).isEqualTo(1);
    }

    @Test
    void unsupportedFiltersFailAndEmptyWorkspaceUsesRealZeroBalances() throws Exception {
        for (String filter :
                List.of(
                        "size=0",
                        "size=201",
                        "page=-1",
                        "fund=CARD",
                        "category=",
                        "from=2026-12-14T00:00:00Z&until=2026-12-13T00:00:00Z")) {
            assertThat(request("/entries?" + filter, "GET", null).statusCode()).isEqualTo(400);
        }
        var empty =
                data(
                        request(
                                "/entries",
                                "GET",
                                null,
                                "MANAGER",
                                OrderPaymentPostgresTest.tenant,
                                OrderPaymentPostgresTest.branch));
        assertThat(empty.path("total").asLong()).isZero();
        assertThat(empty.path("items").size()).isZero();
        assertThat(new BigDecimal(empty.at("/balances/cash").asText())).isZero();
        assertThat(new BigDecimal(empty.at("/balances/bank").asText())).isZero();
    }
}
