package com.bf.table.config;

import com.bf.table.security.AccessVerificationClient;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.bf.table.service.TableRealtimePublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.support.AbstractMessageChannel;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "security.internal.secret-key=test-ws-internal-only",
        "spring.datasource.url=jdbc:h2:mem:tablews;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
})
@ActiveProfiles("test")
@DirtiesContext
class WebSocketSecurityIntegrationTest {
    @MockitoBean
    private AccessVerificationClient accessVerification;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final WebSocketJwtConfigTest.Keys KEYS = createKeys();
    private final List<Client> clients = new ArrayList<>();
    private final List<String> credentials = new ArrayList<>();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Map<String, CompletableFuture<Void>> subscriptions = new ConcurrentHashMap<>();
    @LocalServerPort
    int port;
    @MockitoBean
    StringRedisTemplate redis;
    @Autowired
    TableRealtimePublisher publisher;
    @Autowired
    ApplicationContext context;

    @DynamicPropertySource
    static void trust(DynamicPropertyRegistry properties) {
        properties.add("table.websocket.jwt.issuer", () -> WebSocketJwtConfigTest.Keys.ISSUER);
        properties.add("table.websocket.jwt.audience", () -> WebSocketJwtConfigTest.Keys.AUDIENCE);
        properties.add("table.websocket.jwt.jwk-set-uri", KEYS::uri);
    }

    private static WebSocketJwtConfigTest.Keys createKeys() {
        try {
            return new WebSocketJwtConfigTest.Keys();
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot start isolated test JWKS fixture", failure);
        }
    }

    @BeforeAll
    static void startFixture() {
        assertThat(KEYS.uri()).startsWith("http://127.0.0.1:");
    }

    @AfterAll
    static void stopFixture() {
        KEYS.close();
    }

    private ExecutorChannelInterceptor observer;

    @BeforeEach
    void observeBrokerAndLogs() {
        when(accessVerification.verifyUntil(any(), any(), any())).thenAnswer(call -> System.nanoTime() + TimeUnit.MINUTES.toNanos(5));
        logs.start();
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(logs);
        observer = new ExecutorChannelInterceptor() {
            @Override
            public void afterMessageHandled(Message<?> message, MessageChannel channel,
                                            MessageHandler handler, Exception failure) {
                if (handler instanceof SimpleBrokerMessageHandler && failure == null
                        && SimpMessageHeaderAccessor.getMessageType(message.getHeaders()) == SimpMessageType.SUBSCRIBE) {
                    CompletableFuture<Void> ready = subscriptions.get(
                            SimpMessageHeaderAccessor.getSubscriptionId(message.getHeaders()));
                    if (ready != null) {
                        ready.complete(null);
                    }
                }
            }
        };
        inbound().addInterceptor(observer);
    }

    @AfterEach
    void cleanupAndCheckNoCredentialLogging() {
        clients.forEach(Client::close);
        inbound().removeInterceptor(observer);
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
        logs.stop();
        StringBuilder output = new StringBuilder();
        List<ILoggingEvent> captured;
        synchronized (logs) {
            captured = List.copyOf(logs.list);
        }
        for (ILoggingEvent event : captured) {
            output.append(event.getFormattedMessage());
            if (event.getThrowableProxy() != null) {
                output.append(ThrowableProxyUtil.asString(event.getThrowableProxy()));
            }
        }
        for (String token : credentials) {
            assertThat(output.toString()).doesNotContain(token);
        }
    }

    private AbstractMessageChannel inbound() {
        return context.getBean("clientInboundChannel", AbstractMessageChannel.class);
    }

    private String token(Consumer<JWTClaimsSet.Builder> changes) throws Exception {
        String token = KEYS.token(changes);
        credentials.add(token);
        return token;
    }

    private Client client(boolean sockJs) throws Exception {
        Client client = new Client(sockJs);
        clients.add(client);
        return client;
    }

    private void accepted(Client client, String token) throws Exception {
        client.connect("Authorization:Bearer " + token + "\n");
        assertThat(client.terminal.get(10, TimeUnit.SECONDS)).startsWith("CONNECTED");
    }

    private void subscribe(Client client, String destination) throws Exception {
        String id = UUID.randomUUID().toString();
        CompletableFuture<Void> ready = new CompletableFuture<>();
        subscriptions.put(id, ready);
        client.send("SUBSCRIBE\nid:" + id + "\ndestination:" + destination + "\n\n\0");
        ready.get(10, TimeUnit.SECONDS); // Actual broker handler completed registration.
    }

    private String topic(UUID tenant, UUID branch) {
        return "/topic/tenants/" + tenant + "/branches/" + branch + "/tables";
    }

    @Test
    void headerOnlyConnectCannotAuthenticateThroughRealWebSocket() throws Exception {
        for (boolean sockJs : new boolean[]{false, true}) {
            Client client = client(sockJs);
            client.connect("X-Tenant-Id:" + KEYS.tenant + "\nX-Branch-Id:" + KEYS.branch
                    + "\nX-User-Id:" + KEYS.user + "\n");
            assertThat(client.terminal.get(10, TimeUnit.SECONDS)).doesNotStartWith("CONNECTED");
            client.closed.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void actualDecoderRejectsForgedExpiredWrongIssuerAudienceAndMissingScopeOnBothPaths() throws Exception {
        RSAKey wrongKey = new RSAKeyGenerator(2048).keyID("other").generate();
        List<String> rejected = List.of(
                KEYS.token(builder -> { }, KEYS.header("one"), wrongKey),
                new PlainJWT(KEYS.claims().build()).serialize(),
                token(builder -> builder.expirationTime(Date.from(Instant.now().minusSeconds(2)))),
                token(builder -> builder.issuer("forged-issuer")),
                token(builder -> builder.audience("other-service")),
                token(builder -> builder.claim("branch_id", null)));
        credentials.addAll(rejected);
        for (boolean sockJs : new boolean[]{false, true}) {
            for (String token : rejected) {
                Client client = client(sockJs);
                client.connect("Authorization:Bearer " + token + "\nX-Tenant-Id:" + KEYS.tenant
                        + "\nX-Branch-Id:" + KEYS.branch + "\nX-User-Id:" + KEYS.user + "\n");
                assertThat(client.terminal.get(10, TimeUnit.SECONDS)).doesNotStartWith("CONNECTED");
                client.closed.get(10, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void httpFallbackTransportsAreUnavailableForBothEndpointAliases() throws Exception {
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            for (String endpoint : List.of("/ws/tables", "/ws/pos")) {
                for (String transport : List.of("xhr", "xhr_streaming", "xhr_send", "eventsource", "htmlfile", "jsonp", "jsonp_send")) {
                    boolean post = transport.startsWith("xhr") || transport.endsWith("_send");
                    var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + endpoint
                                    + "/000/" + UUID.randomUUID() + "/" + transport))
                            .timeout(Duration.ofSeconds(2)).header("Content-Type", "application/json")
                            .method(post ? "POST" : "GET", post ? HttpRequest.BodyPublishers.ofString("[]") : HttpRequest.BodyPublishers.noBody())
                            .build();
                    assertThat(http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode())
                            .as("Disabled HTTP transport %s on %s", transport, endpoint).isEqualTo(404);
                }
            }
        }
    }

    @Test
    void nativeAndSockJsReceiveOnlyOwnTenantBranchPublisherEvents() throws Exception {
        UUID otherTenant = UUID.randomUUID();
        UUID otherBranch = UUID.randomUUID();
        Client nativeClient = client(false);
        Client sockJsClient = client(true);
        accepted(nativeClient, token(builder -> { }));
        accepted(sockJsClient, token(builder -> builder.claim("tenant_id", otherTenant.toString())
                .claim("branch_id", otherBranch.toString())));
        subscribe(nativeClient, topic(KEYS.tenant, KEYS.branch));
        subscribe(sockJsClient, topic(otherTenant, otherBranch));
        UUID tableA = UUID.randomUUID();
        UUID tableB = UUID.randomUUID();
        publisher.broadcastTableLocked(KEYS.tenant, KEYS.branch, tableA, KEYS.user.toString());
        publisher.broadcastTableLocked(otherTenant, otherBranch, tableB, KEYS.user.toString());
        String a = nativeClient.messages.poll(10, TimeUnit.SECONDS);
        String b = sockJsClient.messages.poll(10, TimeUnit.SECONDS);
        assertThat(a).contains(tableA.toString(), KEYS.tenant.toString(), KEYS.branch.toString())
                .doesNotContain(tableB.toString());
        assertThat(b).contains(tableB.toString(), otherTenant.toString(), otherBranch.toString())
                .doesNotContain(tableA.toString());
    }

    @Test
    void revokedDecisionDropsNativeAndSockJsOutboundAfterBrokerEnqueue() throws Exception {
        Client nativeClient=client(false),sockJsClient=client(true);
        accepted(nativeClient,token(builder->{}));accepted(sockJsClient,token(builder->{}));
        subscribe(nativeClient,topic(KEYS.tenant,KEYS.branch));subscribe(sockJsClient,topic(KEYS.tenant,KEYS.branch));
        doThrow(new AccessVerificationClient.Denied(401)).when(accessVerification)
                .verifyUntil(any(),eq("MESSAGE"),any());
        publisher.broadcastTableLocked(KEYS.tenant,KEYS.branch,UUID.randomUUID(),KEYS.user.toString());
        nativeClient.closed.get(5,TimeUnit.SECONDS);sockJsClient.closed.get(5,TimeUnit.SECONDS);
        assertThat(nativeClient.messages).isEmpty();assertThat(sockJsClient.messages).isEmpty();
    }

    @Test
    void crossTenantBranchUnknownAndWildcardSubscriptionsCloseTheConnection() throws Exception {
        List<String> forbidden = List.of(topic(UUID.randomUUID(), KEYS.branch),
                topic(KEYS.tenant, UUID.randomUUID()), "/topic/other",
                topic(KEYS.tenant, KEYS.branch) + "/suffix", topic(KEYS.tenant, KEYS.branch) + ".*");
        for (boolean sockJs : new boolean[]{false, true}) {
            for (String destination : forbidden) {
                Client client = client(sockJs);
                accepted(client, token(builder -> { }));
                client.send("SUBSCRIBE\nid:denied\ndestination:" + destination + "\n\n\0");
                client.closed.get(10, TimeUnit.SECONDS);
                assertThat(client.messages).isEmpty();
            }
        }
    }

    @Test
    void conflictingScopeAndDuplicateAuthorizationCannotAuthenticate() throws Exception {
        String token = token(builder -> { });
        for (String headers : List.of(
                "Authorization:Bearer " + token + "\nX-Branch-Id:" + UUID.randomUUID() + "\n",
                "Authorization:Bearer " + token + "\nauthorization:Bearer " + token + "\n")) {
            Client client = client(false);
            client.connect(headers);
            assertThat(client.terminal.get(10, TimeUnit.SECONDS)).doesNotStartWith("CONNECTED");
        }
    }

    @Test
    void subscriberCannotPublishAnEventAsTheServer() throws Exception {
        for (boolean sockJs : new boolean[]{false, true}) {
            Client client = client(sockJs);
            accepted(client, token(builder -> { }));
            subscribe(client, topic(KEYS.tenant, KEYS.branch));
            client.send("SEND\ndestination:" + topic(KEYS.tenant, KEYS.branch) + "\n\nforged-event\0");
            client.closed.get(10, TimeUnit.SECONDS);
            assertThat(client.messages).isEmpty();
        }
    }

    @Test
    void tokenExpiryClosesAnAlreadySubscribedSessionAndReconnectNeedsValidCredentials() throws Exception {
        for (boolean sockJs : new boolean[]{false, true}) {
            Client client = client(sockJs);
            accepted(client, token(builder -> builder.expirationTime(Date.from(Instant.now().plusSeconds(4)))));
            subscribe(client, topic(KEYS.tenant, KEYS.branch));
            publisher.broadcastTableLocked(KEYS.tenant, KEYS.branch, UUID.randomUUID(), KEYS.user.toString());
            assertThat(client.messages.poll(10, TimeUnit.SECONDS)).isNotNull();
            client.closed.get(10, TimeUnit.SECONDS);
            publisher.broadcastTableLocked(KEYS.tenant, KEYS.branch, UUID.randomUUID(), KEYS.user.toString());
            assertThat(client.messages).isEmpty();
            Client reconnected = client(sockJs);
            accepted(reconnected, token(builder -> { }));
            subscribe(reconnected, topic(KEYS.tenant, KEYS.branch));
            UUID table = UUID.randomUUID();
            publisher.broadcastTableLocked(KEYS.tenant, KEYS.branch, table, KEYS.user.toString());
            assertThat(reconnected.messages.poll(10, TimeUnit.SECONDS)).contains(table.toString());
            reconnected.close();
        }
    }

    @Test
    void jwksOutageWithAnUnknownKidCannotFallBackToClientHeaders() throws Exception {
        String token = KEYS.token(builder -> { }, new JWSHeader.Builder(JWSAlgorithm.RS256)
                .keyID("not-cached").build(), KEYS.key);
        credentials.add(token);
        KEYS.available.set(false);
        try {
            Client client = client(false);
            client.connect("Authorization:Bearer " + token + "\nX-Tenant-Id:" + KEYS.tenant
                    + "\nX-Branch-Id:" + KEYS.branch + "\n");
            assertThat(client.terminal.get(10, TimeUnit.SECONDS)).doesNotStartWith("CONNECTED");
        } finally {
            KEYS.available.set(true);
        }
    }

    @Test
    void existingRestAuthenticationBoundaryIsNotChangedByTheWebSocketDecoder() throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + port + "/api/v1/areas?branchId=" + KEYS.branch);
        try (HttpClient http = HttpClient.newHttpClient()) {
            assertThat(http.send(HttpRequest.newBuilder(uri).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
            assertThat(http.send(HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + token(builder -> { }))
                    .GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
            assertThat(http.send(HttpRequest.newBuilder(uri).header("X-Tenant-Id", KEYS.tenant.toString())
                    .header("X-Branch-Id", KEYS.branch.toString()).header("X-User-Id", KEYS.user.toString())
                    .header("X-User-Role", "CASHIER").header("X-Internal-Secret", "test-ws-internal-only")
                    .GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
        }
    }

    private final class Client implements WebSocket.Listener, AutoCloseable {
        final CompletableFuture<String> terminal = new CompletableFuture<>();
        final CompletableFuture<Void> opened = new CompletableFuture<>();
        final CompletableFuture<Void> closed = new CompletableFuture<>();
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final StringBuilder packet = new StringBuilder();
        final StringBuilder stomp = new StringBuilder();
        final HttpClient http = HttpClient.newHttpClient();
        final WebSocket socket;
        final boolean sockJs;

        Client(boolean sockJs) throws Exception {
            this.sockJs = sockJs;
            String path = sockJs ? "/ws/tables/000/" + UUID.randomUUID().toString().replace("-", "") + "/websocket" : "/ws/tables";
            var builder = http.newWebSocketBuilder();
            if (!sockJs) {
                builder.subprotocols("v12.stomp");
            }
            socket = builder.buildAsync(URI.create("ws://127.0.0.1:" + port + path), this)
                    .get(10, TimeUnit.SECONDS);
            opened.get(10, TimeUnit.SECONDS);
        }

        void connect(String headers) throws Exception {
            send("CONNECT\naccept-version:1.2\nhost:localhost\n" + headers + "\n\0");
        }

        void send(String frame) throws Exception {
            socket.sendText(sockJs ? JSON.writeValueAsString(List.of(frame)) : frame, true)
                    .get(10, TimeUnit.SECONDS);
        }

        @Override
        public void onOpen(WebSocket socket) {
            if (!sockJs) {
                opened.complete(null);
            }
            socket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            packet.append(data);
            if (last) {
                String raw = packet.toString();
                packet.setLength(0);
                try {
                    if (!sockJs) {
                        readStomp(raw);
                    } else if ("o".equals(raw)) {
                        opened.complete(null);
                    } else if (raw.startsWith("a")) {
                        for (String frame : JSON.readValue(raw.substring(1), String[].class)) {
                            readStomp(frame);
                        }
                    } else if (raw.startsWith("c")) {
                        closed.complete(null);
                        terminal.complete("CLOSED");
                    }
                } catch (Exception failure) {
                    terminal.completeExceptionally(failure);
                    opened.completeExceptionally(failure);
                }
            }
            socket.request(1);
            return null;
        }

        private void readStomp(String text) {
            stomp.append(text);
            int end;
            while ((end = stomp.indexOf("\0")) >= 0) {
                String frame = stomp.substring(0, end).stripLeading();
                stomp.delete(0, end + 1);
                if (frame.startsWith("CONNECTED") || frame.startsWith("ERROR")) {
                    terminal.complete(frame);
                } else if (frame.startsWith("MESSAGE")) {
                    messages.add(frame);
                }
            }
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
            terminal.complete("CLOSED");
            closed.complete(null);
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            terminal.completeExceptionally(error);
            opened.completeExceptionally(error);
            closed.complete(null);
        }

        @Override
        public void close() {
            socket.abort();
            http.close();
        }
    }
}
