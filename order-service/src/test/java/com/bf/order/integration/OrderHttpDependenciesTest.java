package com.bf.order.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.order.context.OrderScopeContext;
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

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

class OrderHttpDependenciesTest {
    HttpServer server;
    final MockEnvironment env = new MockEnvironment();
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
                    exchange.getRequestBody().readAllBytes();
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
                .withProperty("order.dependencies.kitchen.secret", "qa-kitchen-only");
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
                .withProperty("order.dependencies.kitchen.secret", "qa-kitchen-only");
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
