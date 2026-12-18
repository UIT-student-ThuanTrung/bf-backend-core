package com.bf.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.common.security.VietQrCredentials;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "VIETQR_AUTH_INTERNAL_SECRET=fixture-auth",
    "VIETQR_CALLBACK_FORWARD_SECRET=fixture-callback",
    "gateway.internal-secret=fixture-gateway"
})
@Import(UnavailableRedisTestConfiguration.class)
class VietQrGatewayIntegrationTest {
    private static final UUID TENANT = UUID.randomUUID();

    private static final UUID BRANCH = UUID.randomUUID();

    private static final AtomicReference<String> FORWARDED = new AtomicReference<>();

    private static final String SEPAY_BODY = "{ \"description\": \"Có tiền\", \"id\": 123 }";

    private static final HttpServer UPSTREAM = startUpstream();

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void urls(DynamicPropertyRegistry registry) {
        registry.add("AUTH_SERVICE_URL", () -> "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
        registry.add("ORDER_SERVICE_URL", () -> "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        UPSTREAM.stop(0);
    }

    @Test
    void verifiesBearerBeforeForwardingWithServerOwnedScopeAndCredential() {
        FORWARDED.set(null);
        var client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(15)).build();
        String base = "/vietqr/" + TENANT + "/" + BRANCH;
        String body = """
                {"orderId":"P123456789012","bankaccount":"001234","amount":500,"transType":"C",
                 "transactionid":"vietqr-1","referencenumber":"bank-1","transactiontime":1789000000000}
                """;
        client.post().uri(base + "/api/token_generate").header(HttpHeaders.AUTHORIZATION, "Basic fixture")
                .exchange().expectStatus().isOk().expectHeader().valueEquals("Cache-Control", "no-store")
                .expectBody().jsonPath("$.access_token").isEqualTo("provider-token");

        client.post().uri(base + "/bank/api/transaction-sync").header(HttpHeaders.AUTHORIZATION, "Bearer invalid")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isUnauthorized();
        assertThat(FORWARDED.get()).isNull();

        client.post().uri(base + "/bank/api/transaction-sync").header(HttpHeaders.AUTHORIZATION, "Bearer provider-token")
                .header("X-Tenant-Id", UUID.randomUUID().toString())
                .header(VietQrCredentials.CALLBACK_INTERNAL, "forged")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.object.reftransactionid").isEqualTo("vietqr-1");
        assertThat(FORWARDED.get()).contains("bank-1", "P123456789012");
    }

    @Test
    void forwardsOnlySepayCreditsAuthenticatedByAuthUsingTheOriginalBody() {
        FORWARDED.set(null);
        var client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(15)).build();
        String path = "/sepay/" + TENANT + "/" + BRANCH + "/webhook";
        client.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(SEPAY_BODY)
                .exchange().expectStatus().isUnauthorized();
        assertThat(FORWARDED.get()).isNull();

        client.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(SEPAY_BODY)
                .header("X-SePay-Signature", "signed").header("X-SePay-Timestamp", "123")
                .header("X-Tenant-Id", UUID.randomUUID().toString())
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.success").isEqualTo(true);
        assertThat(FORWARDED.get()).contains("S123456789012", "sepay:BANK-REF");
    }

    private static HttpServer startUpstream() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/v1/vietqr/" + TENANT + "/" + BRANCH + "/issue", exchange -> {
                if (!"fixture-auth".equals(exchange.getRequestHeaders().getFirst(VietQrCredentials.AUTH_INTERNAL))) {
                    respond(exchange, 401, "{}");
                    return;
                }
                respond(exchange, 200, """
                        {"success":true,"code":200,"data":{
                          "access_token":"provider-token","token_type":"Bearer","expires_in":300
                        }}
                        """);
            });
            server.createContext("/internal/v1/vietqr/" + TENANT + "/" + BRANCH + "/validate", exchange -> {
                var headers = exchange.getRequestHeaders();
                if (!"Bearer provider-token".equals(headers.getFirst(HttpHeaders.AUTHORIZATION))
                        || !"fixture-auth".equals(headers.getFirst(VietQrCredentials.AUTH_INTERNAL))) {
                    respond(exchange, 401, "{}");
                    return;
                }
                respond(exchange, 200, "{\"success\":true,\"code\":200}");
            });
            server.createContext("/internal/v1/vietqr/" + TENANT + "/" + BRANCH + "/sepay-webhook", exchange -> {
                var headers = exchange.getRequestHeaders();
                if (!"fixture-auth".equals(headers.getFirst(VietQrCredentials.AUTH_INTERNAL))
                        || !"signed".equals(headers.getFirst("X-SePay-Signature"))
                        || !"123".equals(headers.getFirst("X-SePay-Timestamp"))
                        || !SEPAY_BODY.equals(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))) {
                    respond(exchange, 401, "{}");
                    return;
                }
                respond(exchange, 200, """
                        {"success":true,"code":200,"data":{"orderId":"S123456789012","bankaccount":"001234","amount":1000,
                         "transType":"C","transactionid":"123","referencenumber":"sepay:BANK-REF",
                         "transactiontime":1789000000000}}
                        """);
            });
            server.createContext("/internal/v1/orders/vietqr/receive", exchange -> {
                var headers = exchange.getRequestHeaders();
                if (!TENANT.toString().equals(headers.getFirst("X-Tenant-Id"))
                        || !BRANCH.toString().equals(headers.getFirst("X-Branch-Id"))
                        || !"fixture-callback".equals(headers.getFirst(VietQrCredentials.CALLBACK_INTERNAL))
                        || !"fixture-gateway".equals(headers.getFirst("X-Internal-Secret"))
                        || headers.getFirst(HttpHeaders.AUTHORIZATION) != null) {
                    respond(exchange, 403, "{}");
                    return;
                }
                FORWARDED.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                respond(exchange, 200,
                        "{\"success\":true,\"code\":200,\"data\":{\"transactionId\":\"vietqr-1\",\"status\":\"PAID\"}}");
            });
            server.start();
            return server;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, data.length);
        try (exchange) {
            exchange.getResponseBody().write(data);
        }
    }
}
