package com.bf.order.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;
import com.bf.order.security.OrderScope;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

class ItemPinClientTest {
    @Test
    void verifiesEveryBindingAndNeverUsesGatewayCredentialOrReplaysPin() throws IOException {
        var json = JsonMapper.builder().build();
        var scope =
                new OrderScope(
                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), OrderScope.Role.CASHIER);
        var pos = UUID.randomUUID();
        var reviewer = UUID.randomUUID();
        var id = UUID.randomUUID();
        var secret = UUID.randomUUID().toString();
        var gateway = UUID.randomUUID().toString();
        var calls = new AtomicInteger();
        var decision = new AtomicReference<>("ITEM_CHANGE_VERIFIED");
        var returned = new AtomicReference<>(id);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/internal/order/item-change-pin",
                exchange -> {
                    try (exchange) {
                        calls.incrementAndGet();
                        var headers = exchange.getRequestHeaders();
                        var body = json.readTree(exchange.getRequestBody());
                        if (!secret.equals(headers.getFirst("X-Order-Secret"))
                                || headers.containsKey("X-Internal-Secret")
                                || !"Bearer session".equals(headers.getFirst("Authorization"))
                                || !id.toString().equals(body.path("requestId").asText())
                                || !reviewer.toString().equals(body.path("approverId").asText())
                                || !"1234".equals(body.path("pin").asText())) {
                            exchange.sendResponseHeaders(403, -1);
                            return;
                        }
                        var data =
                                Map.of(
                                        "tenantId", scope.tenantId(),
                                        "branchId", scope.branchId(),
                                        "requesterId", scope.userId(),
                                        "requestId", returned.get(),
                                        "deviceId", pos,
                                        "approverId", reviewer,
                                        "decision", decision.get());
                        var output = json.writeValueAsBytes(Map.of("success", true, "data", data));
                        exchange.sendResponseHeaders(200, output.length);
                        exchange.getResponseBody().write(output);
                    }
                });
        server.start();
        var base = "http://127.0.0.1:" + server.getAddress().getPort();
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer session");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try (var client = new ItemPinClient(base, secret, gateway, json);
                var wrong = new ItemPinClient(base, gateway, gateway, json)) {
            OrderScopeContext.call(
                    scope,
                    () -> {
                        assertThatThrownBy(() -> wrong.verify(id, pos, reviewer, "1234"))
                                .isInstanceOf(OrderFailure.class);
                        assertThatThrownBy(() -> client.verify(id, pos, scope.userId(), "1234"))
                                .hasMessage("ITEM_APPROVAL_DENIED");
                        assertThat(calls.get()).isZero();
                        client.verify(id, pos, reviewer, "1234");
                        returned.set(UUID.randomUUID());
                        assertThatThrownBy(() -> client.verify(id, pos, reviewer, "1234"))
                                .hasMessage("ITEM_APPROVAL_DENIED");
                        returned.set(id);
                        decision.set("LOCKED");
                        assertThatThrownBy(() -> client.verify(id, pos, reviewer, "1234"))
                                .hasMessage("ITEM_PIN_LOCKED");
                        assertThat(calls.get()).isEqualTo(3);
                        return null;
                    });
        } finally {
            RequestContextHolder.resetRequestAttributes();
            server.stop(0);
        }
    }
}
