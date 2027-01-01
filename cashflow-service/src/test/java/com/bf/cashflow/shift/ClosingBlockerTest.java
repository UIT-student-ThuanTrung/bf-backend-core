package com.bf.cashflow.shift;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.cashflow.GlobalExceptionHandler;
import com.bf.cashflow.cashbook.CashbookApi.Scope;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class ClosingBlockerTest {
    @Test
    void onlyVerifiedPreviewReturnsOrderReferences() throws Exception {
        var scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        var shift = UUID.randomUUID();
        var order = UUID.randomUUID();
        var body = """
                {"success":false,"code":409,"errors":{"code":"SHIFT_ORDERS_PENDING"},
                 "data":{"tenantId":"%s","branchId":"%s","shiftId":"%s","more":false,
                 "orders":[{"orderId":"%s","queueNo":"012","reason":"PENDING"}]}}
                """.formatted(scope.tenant(), scope.branch(), shift, order).getBytes(StandardCharsets.UTF_8);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", http -> {
            try (http) {
                http.getResponseHeaders().set("Content-Type", "application/json");
                http.sendResponseHeaders(409, body.length);
                http.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var client = new CounterClient("http://127.0.0.1:" + server.getAddress().getPort(),
                    "test", "test", "", "", "");
            assertThatThrownBy(() -> client.summary(scope, shift, true))
                    .isInstanceOfSatisfying(CounterClient.PendingOrders.class, ex -> {
                        var response = new GlobalExceptionHandler().pending(ex);
                        assertThat(response.getStatusCode().value()).isEqualTo(409);
                        assertThat(response.getBody().data().orders()).containsExactly(
                                new CounterClient.Blocker(order, null, "012", "PENDING"));
                    });
            assertThatThrownBy(() -> client.summary(scope, UUID.randomUUID(), true))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            ex -> assertThat(ex.getStatusCode().value()).isEqualTo(503));
            assertThatThrownBy(() -> client.seal(scope, shift))
                    .isInstanceOf(ResponseStatusException.class)
                    .isNotInstanceOf(CounterClient.PendingOrders.class);
        } finally {
            server.stop(0);
        }
    }
}
