package com.bf.table.config;

import jakarta.annotation.PreDestroy;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;

import java.io.IOException;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Server-owned transport registry. Native headers/session attribute maps are never authority. */
@Component
public class WebSocketSessionLifecycle implements WebSocketHandlerDecoratorFactory, ChannelInterceptor {
    public record Identity(UUID userId, UUID tenantId, UUID branchId, Instant expiresAt) implements Principal {
        @Override
        public String getName() {
            return userId.toString();
        }

        boolean permits(String destination) {
            return ("/topic/tenants/" + tenantId + "/branches/" + branchId + "/tables").equals(destination);
        }
    }

    private static final class Connection {
        final WebSocketSession transport;
        volatile Identity identity;
        ScheduledFuture<?> expiry;

        Connection(WebSocketSession transport) {
            this.transport = transport;
        }

        synchronized void cancel() {
            if (expiry != null) {
                expiry.cancel(false);
            }
        }
    }

    private final ConcurrentMap<String, Connection> connections = new ConcurrentHashMap<>();
    private final Clock clock;
    private final ScheduledThreadPoolExecutor scheduler;

    public WebSocketSessionLifecycle() {
        this(Clock.systemUTC());
    }

    WebSocketSessionLifecycle(Clock clock) {
        this.clock = clock;
        scheduler = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "table-ws-expiry");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    @Override
    public WebSocketHandler decorate(WebSocketHandler handler) {
        return new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                Connection state = new Connection(session);
                if (connections.putIfAbsent(session.getId(), state) != null) {
                    session.close(CloseStatus.POLICY_VIOLATION);
                    return;
                }
                try {
                    super.afterConnectionEstablished(session);
                } catch (Exception failure) {
                    forget(session.getId());
                    throw failure;
                }
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
                forget(session.getId());
                super.afterConnectionClosed(session, status);
            }

            @Override
            public void handleTransportError(WebSocketSession session, Throwable failure) throws Exception {
                forget(session.getId());
                super.handleTransportError(session, failure);
            }
        };
    }

    void authenticate(String sessionId, Identity identity) {
        Connection state = sessionId == null ? null : connections.get(sessionId);
        if (state == null) {
            throw denied();
        }
        synchronized (state) {
            if (state.identity != null || !state.transport.isOpen() || !identity.expiresAt().isAfter(clock.instant())) {
                throw denied();
            }
            state.identity = identity;
            state.expiry = scheduler.schedule(() -> expire(sessionId, state),
                    Math.max(0, Duration.between(clock.instant(), identity.expiresAt()).toMillis()), TimeUnit.MILLISECONDS);
        }
    }

    Identity requireIdentity(String sessionId) {
        Connection state = sessionId == null ? null : connections.get(sessionId);
        if (state == null || state.identity == null || !state.transport.isOpen()) {
            throw denied();
        }
        if (!state.identity.expiresAt().isAfter(clock.instant())) {
            expire(sessionId, state);
            throw denied();
        }
        return state.identity;
    }

    void forget(String sessionId) {
        Connection state = sessionId == null ? null : connections.remove(sessionId);
        if (state != null) {
            state.cancel();
        }
    }

    int pendingExpirations() {
        return scheduler.getQueue().size();
    }

    private void expire(String sessionId, Connection state) {
        if (connections.remove(sessionId, state)) {
            state.cancel();
            try {
                state.transport.close(CloseStatus.POLICY_VIOLATION);
            } catch (IOException ignored) {
                // Authority is already removed: no subsequent inbound/outbound access is possible.
            }
        }
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        if (SimpMessageHeaderAccessor.getMessageType(message.getHeaders()) == SimpMessageType.MESSAGE) {
            try {
                Identity identity = requireIdentity(SimpMessageHeaderAccessor.getSessionId(message.getHeaders()));
                if (!identity.permits(SimpMessageHeaderAccessor.getDestination(message.getHeaders()))) {
                    return null;
                }
            } catch (AccessDeniedException denied) {
                return null;
            }
        }
        return message;
    }

    static AccessDeniedException denied() {
        return new AccessDeniedException("WebSocket access denied");
    }

    @PreDestroy
    public void close() {
        connections.forEach(this::expire);
        scheduler.shutdownNow();
    }
}
