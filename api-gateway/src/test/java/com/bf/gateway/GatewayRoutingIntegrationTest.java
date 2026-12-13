package com.bf.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.bf.gateway.ratelimit.RedisTokenBucketRateLimiter;
import com.bf.gateway.ratelimit.RedisTokenBucketRateLimiter.RateLimitResult;
import com.bf.gateway.security.AccessVerificationClient;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

/** Real Gateway transport characterization; upstreams are owned loopback protocol fixtures. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "gateway.auth.enabled=true",
            "gateway.internal-secret=routing-test-only-secret"
        })
class GatewayRoutingIntegrationTest {

    private static final List<String> SERVICES =
            List.of(
                    "inventory",
                    "catalog",
                    "order",
                    "auth",
                    "recipe",
                    "table",
                    "kitchen",
                    "cashflow",
                    "ai");
    private static final Map<String, DisposableServer> UPSTREAMS = startUpstreams();

    @LocalServerPort private int port;

    @Autowired private RouteLocator routeLocator;

    @MockitoBean private ReactiveJwtDecoder decoder;

    @MockitoBean private AccessVerificationClient verification;

    @MockitoBean private RedisTokenBucketRateLimiter rateLimiter;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        UPSTREAMS.forEach(
                (service, server) -> {
                    registry.add(
                            service.toUpperCase() + "_SERVICE_URL",
                            () -> "http://127.0.0.1:" + server.port());
                    if (service.equals("table") || service.equals("kitchen")) {
                        registry.add(
                                service.toUpperCase() + "_SERVICE_WS_URL",
                                () -> "ws://127.0.0.1:" + server.port());
                    }
                });
    }

    @BeforeEach
    void authenticateFixtureTokensWithoutChangingTheGatewayFilter() {
        when(rateLimiter.isAllowed(anyString()))
                .thenReturn(Mono.just(new RateLimitResult(true, 10000, 10000, 10000)));
        when(decoder.decode(anyString()))
                .thenAnswer(
                        call ->
                                Mono.just(
                                        Jwt.withTokenValue(call.getArgument(0))
                                                .header("alg", "RS256")
                                                .subject("routing-user")
                                                .claim(
                                                        "tenant_id",
                                                        "11111111-1111-1111-1111-111111111111")
                                                .claim(
                                                        "branch_id",
                                                        "22222222-2222-2222-2222-222222222222")
                                                .claim(
                                                        "role",
                                                        "platform-token".equals(call.getArgument(0))
                                                                ? "PLATFORM_ADMIN"
                                                                : "TENANT_ADMIN")
                                                .issuedAt(Instant.now())
                                                .expiresAt(Instant.now().plusSeconds(120))
                                                .build()));
        when(verification.verifyUntil(anyString(), anyString(), anyString()))
                .thenAnswer(call -> Mono.just(System.nanoTime() + TimeUnit.SECONDS.toNanos(5)));
    }

    @AfterAll
    static void stopOwnedUpstreams() {
        UPSTREAMS.values().forEach(DisposableServer::disposeNow);
    }

    @Test
    void recordsEffectiveRegistryAndChecksOverridesOrderAndRouteOwners() throws IOException {
        var routes = routeLocator.getRoutes().collectList().block(Duration.ofSeconds(10));
        assertThat(routes).isNotNull();
        assertThat(routes)
                .extracting(route -> route.getId())
                .contains(
                        "inventory-service-api",
                        "table-service-ws",
                        "kitchen-service-ws",
                        "ai-service-bill-ocr");
        for (var route : routes) {
            String owner = route.getId().substring(0, route.getId().indexOf('-'));
            assertThat(route.getUri().getHost()).isEqualTo("127.0.0.1");
            assertThat(route.getUri().getPort()).isEqualTo(UPSTREAMS.get(owner).port());
            assertThat(route.getOrder()).isZero();
        }
        var target = Path.of("build/ar31-29/effective-overrides.txt");
        Files.createDirectories(target.getParent());
        Files.write(
                target,
                routes.stream()
                        .map(
                                route ->
                                        route.getId()
                                                + " | "
                                                + route.getUri()
                                                + " | order="
                                                + route.getOrder()
                                                + " | "
                                                + route.getPredicate()
                                                + " | "
                                                + route.getFilters())
                        .toList());
    }

    @Test
    void forwardsAllHttpRootsAndSubpathsToTheirOwnersWithMethodQueryHeadersAndBody() {
        Map<String, List<String>> paths =
                Map.of(
                        "inventory",
                        List.of(
                                "ingredients",
                                "stock-balances",
                                "stock-movements",
                                "stock-receipts",
                                "suppliers",
                                "inventory"),
                        "catalog",
                        List.of("products", "categories"),
                        "order",
                        List.of("orders"),
                        "auth",
                        List.of("auth", "platform"),
                        "recipe",
                        List.of("recipes"),
                        "cashflow",
                        List.of("cashbook"),
                        "table",
                        List.of("tables", "areas"),
                        "kitchen",
                        List.of("kitchen", "print"));
        paths.forEach(
                (owner, roots) ->
                        roots.forEach(
                                root -> {
                                    for (String suffix : List.of("", "/", "/routing-probe")) {
                                        String path =
                                                "/api/v1/" + root + suffix + "?probe=a%20b&probe=c";
                                        for (HttpMethod method :
                                                List.of(
                                                        HttpMethod.GET,
                                                        HttpMethod.POST,
                                                        HttpMethod.PUT,
                                                        HttpMethod.PATCH,
                                                        HttpMethod.DELETE)) {
                                            assertSingleMatchingRoute(
                                                    method, path, owner + "-service-api");
                                            client().method(method)
                                                    .uri(
                                                            URI.create(
                                                                    "http://127.0.0.1:"
                                                                            + port
                                                                            + path))
                                                    .headers(
                                                            headers ->
                                                                    headers.setBearerAuth(
                                                                            root.equals("platform")
                                                                                    ? "platform-token"
                                                                                    : "routing-token"))
                                                    .header("X-Routing-Probe", "preserved")
                                                    .contentType(MediaType.TEXT_PLAIN)
                                                    .bodyValue("routing-body")
                                                    .exchange()
                                                    .expectStatus()
                                                    .isOk()
                                                    .expectHeader()
                                                    .valueEquals("X-Upstream", owner)
                                                    .expectHeader()
                                                    .valueEquals("X-Observed-Probe", "preserved")
                                                    .expectBody(String.class)
                                                    .isEqualTo(
                                                            method + " " + path + " routing-body");
                                        }
                                    }
                                }));
    }

    @Test
    void rewritesEveryServiceDocsPathWithoutChangingItsQuery() {
        for (String service : SERVICES) {
            if (!service.equals("ai")) {
                assertSingleMatchingRoute(
                        HttpMethod.GET,
                        "/v3/api-docs/" + service + "-service",
                        service + "-service-docs");
                client().get()
                        .uri("/v3/api-docs/" + service + "-service?group=probe")
                        .exchange()
                        .expectStatus()
                        .isOk()
                        .expectHeader()
                        .valueEquals("X-Upstream", service)
                        .expectBody(String.class)
                        .isEqualTo("GET /v3/api-docs?group=probe ");
            }
        }
    }

    @Test
    void preservesBothOcrPostPathsMultipartAndMethodRestriction() {
        String multipart =
                "--routing\r\n"
                        + "Content-Disposition: form-data; name=\"file\"; filename=\"bill.png\"\r\n"
                        + "Content-Type: image/png\r\n\r\n"
                        + "fixture-bytes\r\n"
                        + "--routing--\r\n";
        for (String path : List.of("/api/v1/ai/bill-ocr", "/api/v1/ai/bill-ocr/review")) {
            assertSingleMatchingRoute(HttpMethod.POST, path, "ai-service-bill-ocr");
            client().post()
                    .uri(path)
                    .headers(headers -> headers.setBearerAuth("routing-token"))
                    .contentType(MediaType.parseMediaType("multipart/form-data; boundary=routing"))
                    .bodyValue(multipart)
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectHeader()
                    .valueEquals("X-Upstream", "ai")
                    .expectBody(String.class)
                    .isEqualTo("POST " + path + " " + multipart);
            client().get().uri(path).exchange().expectStatus().isNotFound();
        }
    }

    @Test
    void forwardsNativeAndSockJsWebsocketUpgradePaths() throws Exception {
        for (String owner : List.of("table", "kitchen")) {
            for (String suffix : List.of("", "/websocket", "/001/session/websocket")) {
                String path = "/ws/" + (owner.equals("table") ? "tables" : "kitchen") + suffix;
                assertSingleMatchingRoute(HttpMethod.GET, path, owner + "-service-ws");
                String reply = websocketEcho(path + "?probe=ws");
                assertThat(reply).isEqualTo(owner + " " + path + "?probe=ws routing-frame");
            }
        }
    }

    @Test
    void rejectsUnsupportedSockJsHttpFallbackTransports() {
        for (String owner : List.of("table", "kitchen")) {
            String root = "/ws/" + (owner.equals("table") ? "tables" : "kitchen");
            // Both receivers explicitly support WebSocket transport only, not cached HTTP fallback.
            for (String suffix : List.of("/001/session/xhr", "/001/session/xhr_send")) {
                client().post()
                        .uri(root + suffix)
                        .bodyValue("sockjs-body")
                        .exchange()
                        .expectStatus()
                        .isEqualTo(405)
                        .expectHeader()
                        .doesNotExist("X-Upstream");
            }
        }
    }

    @Test
    void preservesPublicProtectedInternalAndCorsBoundaries() {
        client().post()
                .uri("/api/v1/auth/login")
                .bodyValue("public-login")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .valueEquals("X-Upstream", "auth");
        for (String path :
                List.of(
                        "/api/v1/ingredients",
                        "/api/v1/products",
                        "/api/v1/orders",
                        "/api/v1/auth",
                        "/api/v1/recipes",
                        "/api/v1/tables",
                        "/api/v1/kitchen")) {
            client().get()
                    .uri(path)
                    .exchange()
                    .expectStatus()
                    .isUnauthorized()
                    .expectHeader()
                    .doesNotExist("X-Upstream");
        }
        for (String path : List.of("/internal/access/verify", "/internal/tables/sync")) {
            client().post()
                    .uri(path)
                    .exchange()
                    .expectStatus()
                    .isNotFound()
                    .expectHeader()
                    .doesNotExist("X-Upstream");
        }
        for (String path : List.of("/api/v1/ai/bill-ocr", "/api/v1/tables", "/ws/kitchen")) {
            client().options()
                    .uri(path)
                    .header("Origin", "http://localhost:3000")
                    .header("Access-Control-Request-Method", "POST")
                    .header("Access-Control-Request-Headers", "authorization,content-type")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectHeader()
                    .valueEquals("Access-Control-Allow-Origin", "http://localhost:3000")
                    .expectHeader()
                    .valueEquals("Access-Control-Allow-Credentials", "true");
        }
    }

    private void assertSingleMatchingRoute(HttpMethod method, String path, String expectedId) {
        var routes = routeLocator.getRoutes().collectList().block(Duration.ofSeconds(10));
        assertThat(routes).isNotNull();
        var matches =
                routes.stream()
                        .filter(
                                route ->
                                        Boolean.TRUE.equals(
                                                Mono.from(
                                                                route.getPredicate()
                                                                        .apply(
                                                                                MockServerWebExchange
                                                                                        .from(
                                                                                                MockServerHttpRequest
                                                                                                        .method(
                                                                                                                method,
                                                                                                                URI
                                                                                                                        .create(
                                                                                                                                path))
                                                                                                        .build())))
                                                        .block(Duration.ofSeconds(10))))
                        .map(route -> route.getId())
                        .toList();
        assertThat(matches)
                .as("effective matches for %s %s", method, path)
                .containsExactly(expectedId);
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }

    private String websocketEcho(String path) throws Exception {
        var reply = new CompletableFuture<String>();
        // Register receive demand with the handshake, before sending the first frame.
        try (var client = HttpClient.newHttpClient()) {
            var socket =
                    client.newWebSocketBuilder()
                            .connectTimeout(Duration.ofSeconds(10))
                            .buildAsync(
                                    URI.create("ws://127.0.0.1:" + port + path),
                                    new WebSocket.Listener() {
                                        private final StringBuilder text = new StringBuilder();

                                        @Override
                                        public void onOpen(WebSocket webSocket) {
                                            webSocket.request(1);
                                        }

                                        @Override
                                        public CompletionStage<?> onText(
                                                WebSocket webSocket,
                                                CharSequence data,
                                                boolean last) {
                                            text.append(data);
                                            if (last) {
                                                reply.complete(text.toString());
                                            } else {
                                                webSocket.request(1);
                                            }
                                            return CompletableFuture.completedFuture(null);
                                        }

                                        @Override
                                        public void onError(
                                                WebSocket webSocket, Throwable failure) {
                                            reply.completeExceptionally(failure);
                                        }
                                    })
                            .get(10, TimeUnit.SECONDS);
            try {
                socket.sendText("routing-frame", true).get(10, TimeUnit.SECONDS);
                return reply.get(10, TimeUnit.SECONDS);
            } finally {
                socket.abort();
            }
        }
    }

    private static Map<String, DisposableServer> startUpstreams() {
        Map<String, DisposableServer> servers = new LinkedHashMap<>();
        try {
            for (String service : SERVICES) {
                servers.put(
                        service,
                        HttpServer.create()
                                .host("127.0.0.1")
                                .port(0)
                                .handle(
                                        (request, response) -> {
                                            if ("websocket"
                                                    .equalsIgnoreCase(
                                                            request.requestHeaders()
                                                                    .get("Upgrade"))) {
                                                return response.sendWebsocket(
                                                        (inbound, outbound) ->
                                                                outbound.sendString(
                                                                        inbound.receive()
                                                                                .asString()
                                                                                .map(
                                                                                        frame ->
                                                                                                service
                                                                                                        + " "
                                                                                                        + request
                                                                                                                .uri()
                                                                                                        + " "
                                                                                                        + frame)));
                                            }
                                            response.header("X-Upstream", service);
                                            String probe =
                                                    request.requestHeaders().get("X-Routing-Probe");
                                            if (probe != null) {
                                                response.header("X-Observed-Probe", probe);
                                            }
                                            return response.sendString(
                                                    request.receive()
                                                            .aggregate()
                                                            .asString()
                                                            .defaultIfEmpty("")
                                                            .map(
                                                                    body ->
                                                                            request.method().name()
                                                                                    + " "
                                                                                    + request.uri()
                                                                                    + " "
                                                                                    + body));
                                        })
                                .bindNow());
            }
            return servers;
        } catch (RuntimeException failure) {
            servers.values().forEach(DisposableServer::disposeNow);
            throw failure;
        }
    }
}
