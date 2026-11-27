package com.bf.table.config;

import org.junit.jupiter.api.AfterEach;
import com.bf.table.security.AccessVerificationClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import static org.mockito.Mockito.lenient;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.TextMessage;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WebSocketAuthChannelInterceptorTest {
    private final UUID tenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final Instant expires = Instant.now().plusSeconds(3600);
    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());
    private final MessageChannel channel = mock(MessageChannel.class);
    private final JwtDecoder decoder = mock(JwtDecoder.class);
    private final WebSocketSession socket = mock(WebSocketSession.class);
    private final AccessVerificationClient verification=mock(AccessVerificationClient.class);
    private WebSocketSessionLifecycle sessions;
    private WebSocketAuthChannelInterceptor interceptor;

    @BeforeEach
    void setup() throws Exception {
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        lenient().when(verification.verifyUntil(any(),any(),any())).thenAnswer(call->System.nanoTime()+1_000_000_000L);
        sessions = new WebSocketSessionLifecycle(clock, verification);
        when(socket.getId()).thenReturn("transport");
        when(socket.isOpen()).thenReturn(true);
        sessions.decorate(new TextWebSocketHandler()).afterConnectionEstablished(socket);
        interceptor = new WebSocketAuthChannelInterceptor(decoder, sessions, verification);
        when(decoder.decode("valid")).thenReturn(Jwt.withTokenValue("valid").header("alg", "RS256")
                .header("kid", "test").subject(user.toString()).claim("tenant_id", tenant.toString())
                .claim("branch_id", branch.toString()).claim("aud", List.of("bf-table-ws"))
                .issuedAt(Instant.now().minusSeconds(10)).expiresAt(expires).build());
    }

    @AfterEach
    void cleanup() {
        sessions.close();
    }

    private StompHeaderAccessor frame(StompCommand command, String destination, String... authorization) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setSessionId("transport");
        accessor.setSessionAttributes(new HashMap<>());
        accessor.setDestination(destination);
        accessor.setLeaveMutable(true);
        for (String value : authorization) {
            accessor.addNativeHeader("Authorization", value);
        }
        return accessor;
    }

    private Message<?> send(StompHeaderAccessor accessor) {
        return interceptor.preSend(MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()), channel);
    }

    private void connect() {
        send(frame(StompCommand.CONNECT, null, "Bearer valid"));
    }

    private String topic(UUID tenantId, UUID branchId) {
        return "/topic/tenants/" + tenantId + "/branches/" + branchId + "/tables";
    }

    @Test
    void headerOnlyAndSessionMapCannotCreateAuthority() {
        StompHeaderAccessor accessor = frame(StompCommand.CONNECT, null);
        accessor.addNativeHeader("X-Tenant-Id", tenant.toString());
        accessor.addNativeHeader("X-Branch-Id", branch.toString());
        accessor.addNativeHeader("X-User-Id", user.toString());
        assertThatThrownBy(() -> send(accessor)).isInstanceOf(AccessDeniedException.class);
        StompHeaderAccessor subscribe = frame(StompCommand.SUBSCRIBE, topic(tenant, branch));
        subscribe.getSessionAttributes().put("SESSION_TENANT_ID", tenant);
        subscribe.getSessionAttributes().put("SESSION_BRANCH_ID", branch);
        assertThatThrownBy(() -> send(subscribe)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(decoder);
    }

    @Test
    void validConnectBindsPrincipalAndRemovesBearerFromHeaders() {
        StompHeaderAccessor accessor = frame(StompCommand.CONNECT, null, "Bearer valid");
        Message<?> result = send(accessor);
        assertThat(MessageHeaderAccessor.getAccessor(result, StompHeaderAccessor.class).getUser().getName())
                .isEqualTo(user.toString());
        assertThat(accessor.getNativeHeader("Authorization")).isNull();
        assertThat(sessions.requireIdentity("transport").tenantId()).isEqualTo(tenant);
    }

    @Test
    void conflictingNativeScopeDoesNotOverrideSignedClaims() {
        StompHeaderAccessor accessor = frame(StompCommand.CONNECT, null, "Bearer valid");
        accessor.addNativeHeader("X-Branch-Id", UUID.randomUUID().toString());
        assertThatThrownBy(() -> send(accessor)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> sessions.requireIdentity("transport")).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void decoderFailureAndDuplicateAuthorizationDenyWithoutHeaderFallback() {
        when(decoder.decode("bad")).thenThrow(new BadJwtException("invalid"));
        StompHeaderAccessor bad = frame(StompCommand.CONNECT, null, "Bearer bad");
        assertThatThrownBy(() -> send(bad)).isInstanceOf(AccessDeniedException.class);
        assertThat(bad.getNativeHeader("Authorization")).isNull();
        assertThatThrownBy(() -> send(frame(StompCommand.CONNECT, null, "Bearer valid", "Bearer valid")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void duplicateConnectCannotSwapIdentity() {
        connect();
        assertThatThrownBy(this::connect).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void missingTransportCannotAuthenticateEvenWithAMockedVerifiedJwt() {
        StompHeaderAccessor accessor = frame(StompCommand.CONNECT, null, "Bearer valid");
        accessor.setSessionId("not-a-registered-transport");
        assertThatThrownBy(() -> send(accessor)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void onlyExactAuthorizedTopicIsAllowedAndMapTamperingDoesNotChangeScope() {
        connect();
        assertThat(send(frame(StompCommand.SUBSCRIBE, topic(tenant, branch)))).isNotNull();
        for (String destination : new String[]{null, "/topic/other", topic(tenant, branch) + "/secret",
                topic(tenant, branch) + ".*", topic(tenant, UUID.randomUUID()), topic(UUID.randomUUID(), branch)}) {
            StompHeaderAccessor subscribe = frame(StompCommand.SUBSCRIBE, destination);
            subscribe.getSessionAttributes().put("SESSION_BRANCH_ID", UUID.randomUUID());
            assertThatThrownBy(() -> send(subscribe)).isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    void clientCannotPublishBrokerEvents() {
        connect();
        assertThatThrownBy(() -> send(frame(StompCommand.SEND, topic(tenant, branch))))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void expiryRemovesAuthorityClosesTransportAndBlocksOutboundMessages() throws Exception {
        connect();
        SimpMessageHeaderAccessor outbound = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        outbound.setSessionId("transport");
        outbound.setDestination(topic(tenant, branch));
        Message<?> message = MessageBuilder.createMessage(new byte[0], outbound.getMessageHeaders());
        assertThat(sessions.preSend(message, channel)).isSameAs(message);
        now.set(expires.plusMillis(1));
        assertThat(sessions.preSend(message, channel)).isNull();
        verify(socket).close(CloseStatus.POLICY_VIOLATION);
        assertThatThrownBy(() -> send(frame(StompCommand.SUBSCRIBE, topic(tenant, branch))))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void outboundWrongScopeOrUnknownTransportIsDropped() {
        connect();
        SimpMessageHeaderAccessor outbound = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        outbound.setSessionId("transport");
        outbound.setDestination(topic(tenant, UUID.randomUUID()));
        assertThat(sessions.preSend(MessageBuilder.createMessage(new byte[0], outbound.getMessageHeaders()), channel)).isNull();
    }

    @Test
    void disconnectRemovesIdentityAndRequiresANewTransport() {
        connect();
        send(frame(StompCommand.DISCONNECT, null));
        assertThat(sessions.pendingExpirations()).isZero();
        assertThatThrownBy(() -> sessions.requireIdentity("transport")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(this::connect).isInstanceOf(AccessDeniedException.class);
    }
    @Test
    void revocationAfterEnqueueIsRecheckedAtActualTransportSend() throws Exception {
        WebSocketSession transport=mock(WebSocketSession.class);
        when(transport.getId()).thenReturn("dispatch");when(transport.isOpen()).thenReturn(true);
        var delegated=new AtomicReference<WebSocketSession>();
        sessions.decorate(new TextWebSocketHandler() {
            @Override public void afterConnectionEstablished(WebSocketSession session){delegated.set(session);}
        }).afterConnectionEstablished(transport);
        sessions.authenticate("dispatch",new WebSocketSessionLifecycle.Identity(user,tenant,branch,expires),"signed");
        TextMessage queued=new TextMessage("MESSAGE\ndestination:"+topic(tenant,branch)+"\n\nprotected-payload\0");
        doThrow(new AccessVerificationClient.Denied(401)).when(verification).verifyUntil(any(),any(),any());
        delegated.get().sendMessage(queued);
        verify(transport,never()).sendMessage(any());
        verify(transport).close(CloseStatus.POLICY_VIOLATION);
    }

    @Test
    void binaryMessageRevocationAfterEnqueueCannotReachTransport() throws Exception {
        WebSocketSession transport = mock(WebSocketSession.class);
        when(transport.getId()).thenReturn("binary-dispatch");
        when(transport.isOpen()).thenReturn(true);
        var delegated = new AtomicReference<WebSocketSession>();
        sessions.decorate(new TextWebSocketHandler() {
            @Override public void afterConnectionEstablished(WebSocketSession session) {
                delegated.set(session);
            }
        }).afterConnectionEstablished(transport);
        sessions.authenticate("binary-dispatch", new WebSocketSessionLifecycle.Identity(user, tenant, branch, expires), "signed");
        BinaryMessage queued = new BinaryMessage(("MESSAGE\r\ndestination:" + topic(tenant, branch)
                + "\r\n\r\nprotected-payload\0").getBytes(StandardCharsets.UTF_8));
        doThrow(new AccessVerificationClient.Denied(401)).when(verification).verifyUntil(any(), any(), any());
        delegated.get().sendMessage(queued);
        verify(transport, never()).sendMessage(any());
        verify(transport).close(CloseStatus.POLICY_VIOLATION);
    }

    @Test
    void expiryDuringVerificationCannotReachTransport() throws Exception {
        WebSocketSession transport=mock(WebSocketSession.class);
        when(transport.getId()).thenReturn("deadline");when(transport.isOpen()).thenReturn(true);
        var delegated=new AtomicReference<WebSocketSession>();
        sessions.decorate(new TextWebSocketHandler() {
            @Override public void afterConnectionEstablished(WebSocketSession session){delegated.set(session);}
        }).afterConnectionEstablished(transport);
        sessions.authenticate("deadline",new WebSocketSessionLifecycle.Identity(user,tenant,branch,expires),"signed");
        doAnswer(call->{now.set(expires.plusMillis(1));return System.nanoTime()+1_000_000_000L;}).when(verification).verifyUntil(any(),any(),any());
        delegated.get().sendMessage(new TextMessage("MESSAGE\n\nprotected-payload\0"));
        verify(transport,never()).sendMessage(any());
        verify(transport).close(CloseStatus.POLICY_VIOLATION);
    }

    @Test void queuedConnectCannotReachBrokerAfterItsDecisionDeadline() throws Exception {
        var accessor=frame(StompCommand.CONNECT,null,"Bearer valid");Message<?> message=send(accessor);
        accessor.setHeader(WebSocketAuthChannelInterceptor.ADMISSION_DEADLINE,System.nanoTime()-1);
        assertThatThrownBy(()->interceptor.beforeHandle(message,channel,mock(MessageHandler.class))).isInstanceOf(AccessDeniedException.class);
        verify(socket).close(CloseStatus.POLICY_VIOLATION);
    }
    @Test void queuedSubscribeCannotReuseAnExpiredDecision() throws Exception {
        connect();var accessor=frame(StompCommand.SUBSCRIBE,topic(tenant,branch));Message<?> message=send(accessor);
        accessor.setHeader(WebSocketAuthChannelInterceptor.ADMISSION_DEADLINE,System.nanoTime()-1);
        assertThatThrownBy(()->interceptor.beforeHandle(message,channel,mock(MessageHandler.class))).isInstanceOf(AccessDeniedException.class);
        verify(socket).close(CloseStatus.POLICY_VIOLATION);
    }

}
