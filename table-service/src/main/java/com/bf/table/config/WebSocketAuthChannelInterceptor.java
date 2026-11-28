package com.bf.table.config;

import org.springframework.beans.factory.annotation.Qualifier;
import com.bf.table.security.AccessVerificationClient;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Authenticates a transport once, then authorizes a branch-bound, subscription-only feed. */
@Component
public class WebSocketAuthChannelInterceptor implements ExecutorChannelInterceptor {
    static final String ADMISSION_DEADLINE="table.access.admission.deadline";
    private final JwtDecoder decoder;
    private final AccessVerificationClient verification;
    private final WebSocketSessionLifecycle sessions;
    private final ThreadPoolExecutor decoding=new ThreadPoolExecutor(4,8,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32),
        task->{Thread thread=new Thread(task,"table-ws-jwt");thread.setDaemon(true);return thread;},new ThreadPoolExecutor.AbortPolicy());
    @PreDestroy public void close() { decoding.shutdownNow(); }

    public WebSocketAuthChannelInterceptor(@Qualifier("tableWebSocketJwtDecoder") JwtDecoder decoder,
                                          WebSocketSessionLifecycle sessions, AccessVerificationClient verification) {
        this.decoder = decoder;
        this.verification=verification;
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
                long started=System.nanoTime();
                var pending=decoding.submit(()->decoder.decode(credentials.getFirst().substring(7).trim()));
                Jwt jwt;
                try { jwt=pending.get(1000,TimeUnit.MILLISECONDS); }
                catch(Exception failure) { pending.cancel(true);throw WebSocketSessionLifecycle.denied(); }
                WebSocketSessionLifecycle.Identity identity = identityFrom(jwt);
                checkScopeHeader(accessor, "X-Tenant-Id", identity.tenantId());
                checkScopeHeader(accessor, "X-Branch-Id", identity.branchId());
                checkScopeHeader(accessor, "X-User-Id", identity.userId());
                String credential=credentials.getFirst().substring(7).trim();
                long deadline=verification.verifyUntil(credential,"CONNECT","/ws/tables");
                if(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)>=2000 || !identity.expiresAt().isAfter(Instant.now())) throw WebSocketSessionLifecycle.denied();
                sessions.authenticate(accessor.getSessionId(), identity, credential);
                accessor.setUser(identity);
                accessor.setHeader(ADMISSION_DEADLINE,Math.min(deadline,started+TimeUnit.SECONDS.toNanos(1)));
                return message;
            } catch (JwtException | IllegalArgumentException failure) {
                throw WebSocketSessionLifecycle.denied();
            }
        }
        WebSocketSessionLifecycle.Identity identity = sessions.requireIdentity(accessor.getSessionId());
        if (command == StompCommand.SUBSCRIBE && identity.permits(accessor.getDestination())) {
            long deadline=sessions.verify(accessor.getSessionId(),"SUBSCRIBE");
            accessor.setHeader(ADMISSION_DEADLINE,deadline);
            accessor.setUser(identity);
            return message;
        }
        if (command == StompCommand.UNSUBSCRIBE) {
            return message;
        }
        throw WebSocketSessionLifecycle.denied();
    }

    @Override
    public Message<?> beforeHandle(Message<?> message,MessageChannel channel,MessageHandler handler) {
        if(SimpMessageHeaderAccessor.getMessageType(message.getHeaders())==SimpMessageType.HEARTBEAT)return message;
        StompHeaderAccessor accessor=MessageHeaderAccessor.getAccessor(message,StompHeaderAccessor.class);
        if(accessor==null)throw WebSocketSessionLifecycle.denied();
        StompCommand command=accessor.getCommand();
        if(command==StompCommand.CONNECT || command==StompCommand.STOMP || command==StompCommand.SUBSCRIBE) {
            try {
                Object value=accessor.getHeader(ADMISSION_DEADLINE);
                if(!(value instanceof Long deadline) || System.nanoTime()>=deadline)throw WebSocketSessionLifecycle.denied();
                var identity=sessions.requireIdentity(accessor.getSessionId());
                if(command==StompCommand.SUBSCRIBE && !identity.permits(accessor.getDestination()))throw WebSocketSessionLifecycle.denied();
            } catch(RuntimeException denied) { sessions.reject(accessor.getSessionId());throw WebSocketSessionLifecycle.denied(); }
        }
        return message;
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