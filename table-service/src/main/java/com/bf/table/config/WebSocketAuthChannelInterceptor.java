package com.bf.table.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Authenticates a transport once, then authorizes a branch-bound, subscription-only feed. */
@Component
public class WebSocketAuthChannelInterceptor implements ChannelInterceptor {
    private final JwtDecoder decoder;
    private final WebSocketSessionLifecycle sessions;

    public WebSocketAuthChannelInterceptor(@Qualifier("tableWebSocketJwtDecoder") JwtDecoder decoder,
                                          WebSocketSessionLifecycle sessions) {
        this.decoder = decoder;
        this.sessions = sessions;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        if (SimpMessageHeaderAccessor.getMessageType(message.getHeaders()) == SimpMessageType.HEARTBEAT) {
            return message;
        }
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) {
            throw WebSocketSessionLifecycle.denied();
        }
        // Remove credentials before a framework error can render message headers to logs.
        List<String> credentials = new ArrayList<>();
        for (String header : new ArrayList<>(accessor.toNativeHeaderMap().keySet())) {
            if ("Authorization".equalsIgnoreCase(header)) {
                List<String> values = accessor.getNativeHeader(header);
                accessor.removeNativeHeader(header);
                if (values == null || values.stream().anyMatch(Objects::isNull)) {
                    throw WebSocketSessionLifecycle.denied();
                }
                credentials.addAll(values);
            }
        }
        StompCommand command = accessor.getCommand();
        if (command == StompCommand.DISCONNECT) {
            sessions.forget(accessor.getSessionId());
            return message;
        }
        if (command == StompCommand.CONNECT || command == StompCommand.STOMP) {
            if (credentials.size() != 1 || !credentials.getFirst().startsWith("Bearer ")) {
                throw WebSocketSessionLifecycle.denied();
            }
            try {
                Jwt jwt = decoder.decode(credentials.getFirst().substring(7).trim());
                WebSocketSessionLifecycle.Identity identity = identityFrom(jwt);
                checkScopeHeader(accessor, "X-Tenant-Id", identity.tenantId());
                checkScopeHeader(accessor, "X-Branch-Id", identity.branchId());
                checkScopeHeader(accessor, "X-User-Id", identity.userId());
                sessions.authenticate(accessor.getSessionId(), identity);
                accessor.setUser(identity);
                return message;
            } catch (JwtException | IllegalArgumentException failure) {
                throw WebSocketSessionLifecycle.denied();
            }
        }
        WebSocketSessionLifecycle.Identity identity = sessions.requireIdentity(accessor.getSessionId());
        if (command == StompCommand.SUBSCRIBE && identity.permits(accessor.getDestination())) {
            accessor.setUser(identity);
            return message;
        }
        if (command == StompCommand.UNSUBSCRIBE) {
            return message;
        }
        throw WebSocketSessionLifecycle.denied();
    }

    static WebSocketSessionLifecycle.Identity identityFrom(Jwt jwt) {
        Instant expires = jwt.getExpiresAt();
        if (expires == null || !expires.isAfter(Instant.now())) {
            throw new IllegalArgumentException("Expired WebSocket identity");
        }
        return new WebSocketSessionLifecycle.Identity(uuid(jwt.getClaims().get("sub")),
                uuid(jwt.getClaims().get("tenant_id")), uuid(jwt.getClaims().get("branch_id")), expires);
    }

    private static UUID uuid(Object value) {
        if (!(value instanceof String text) || !text.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException("Invalid WebSocket scope");
        }
        return UUID.fromString(text);
    }

    private static void checkScopeHeader(StompHeaderAccessor accessor, String name, UUID expected) {
        List<String> values = accessor.getNativeHeader(name);
        if (values != null && (values.size() != 1 || !expected.equals(uuid(values.getFirst())))) {
            throw WebSocketSessionLifecycle.denied();
        }
    }
}