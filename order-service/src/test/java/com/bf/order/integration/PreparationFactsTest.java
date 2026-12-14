package com.bf.order.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.SentItemChange;
import com.bf.order.security.OrderDownstreamHeaders;
import com.bf.order.security.OrderScope;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

class PreparationFactsTest {
    @Test
    void orderAcceptsOnlyMatchingKitchenProgressAndNeverForwardsUserAuthority() throws IOException {
        var json = JsonMapper.builder().build();
        var tenant = UUID.randomUUID();
        var branch = UUID.randomUUID();
        var item = UUID.randomUUID();
        var part = UUID.randomUUID();
        var caller = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.CASHIER);
        var state = new AtomicReference<>("DONE");
        var returnedBranch = new AtomicReference<>(branch);
        var secret = UUID.randomUUID().toString();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/internal/kitchen/item-progress",
                exchange -> {
                    try (exchange) {
                        var headers = exchange.getRequestHeaders();
                        var body = json.readTree(exchange.getRequestBody());
                        if (!secret.equals(headers.getFirst("X-Internal-Secret"))
                                || headers.containsKey("X-User-Id")
                                || headers.containsKey("Authorization")
                                || !tenant.toString().equals(headers.getFirst("X-Tenant-Id"))
                                || !branch.toString().equals(headers.getFirst("X-Branch-Id"))
                                || !item.toString().equals(body.path("orderItemId").asText())) {
                            exchange.sendResponseHeaders(403, -1);
                            return;
                        }
                        var parts = List.of(Map.of("partId", part, "state", state.get()));
                        var data = Map.of("tenantId", tenant, "branchId", returnedBranch.get(),
                                "orderItemId", item, "parts", parts);
                        var bytes = json.writeValueAsBytes(Map.of("success", true, "data", data));
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    }
                });
        server.start();
        var endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/internal/kitchen/item-progress";
        var env = new MockEnvironment()
                .withProperty("order.dependencies.kitchen.item-progress-url", endpoint)
                .withProperty("order.dependencies.kitchen.secret", secret);
        var headers = new OrderDownstreamHeaders(UUID.randomUUID().toString());
        try (var client = new OrderHttpDependencies(env, headers, json, 3000)) {
            OrderScopeContext.call(
                    caller,
                    () -> {
                        assertThat(client.preparation(item))
                                .containsExactly(new SentItemChange.Fact(part, SentItemChange.State.DONE));
                        state.set("SENT_WITHOUT_KDS");
                        assertThatThrownBy(() -> client.preparation(item)).hasMessage("PREPARATION_UNVERIFIED");
                        state.set("QUEUED");
                        returnedBranch.set(UUID.randomUUID());
                        assertThatThrownBy(() -> client.preparation(item)).hasMessage("PREPARATION_UNVERIFIED");
                        return null;
                    });
        } finally {
            server.stop(0);
        }
    }
}
