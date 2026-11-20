package com.bf.kitchen.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * WebSocket STOMP Interceptor for Kitchen KDS / POS:
 * - CONNECT: Extract & authenticate tenantId, branchId, userId from JWT or headers.
 * - SUBSCRIBE: Restrict subscription strictly to /topic/tenants/{tenantId}/branches/{branchId}/**.
 */
@Component
@Slf4j
public class KitchenWebSocketAuthChannelInterceptor implements ChannelInterceptor {

    public static final String SESSION_TENANT_ID = "SESSION_TENANT_ID";
    public static final String SESSION_BRANCH_ID = "SESSION_BRANCH_ID";
    public static final String SESSION_USER_ID = "SESSION_USER_ID";

    private static final Pattern TOPIC_PATTERN = Pattern.compile(
            "^/topic/tenants/([0-9a-fA-F\\-]+)/branches/([0-9a-fA-F\\-]+)/.*$");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) {
            return message;
        }

        StompCommand command = accessor.getCommand();
        if (StompCommand.CONNECT.equals(command)) {
            handleConnect(accessor);
        } else if (StompCommand.SUBSCRIBE.equals(command)) {
            handleSubscribe(accessor);
        }

        return message;
    }

    private void handleConnect(StompHeaderAccessor accessor) {
        String tenantHeader = accessor.getFirstNativeHeader("X-Tenant-Id");
        String branchHeader = accessor.getFirstNativeHeader("X-Branch-Id");
        String userHeader = accessor.getFirstNativeHeader("X-User-Id");
        String authHeader = accessor.getFirstNativeHeader("Authorization");

        UUID tenantId = null;
        UUID branchId = null;
        String userId = userHeader;

        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7).trim();
            try {
                String[] parts = token.split("\\.");
                if (parts.length >= 2) {
                    byte[] decoded = Base64.getUrlDecoder().decode(parts[1]);
                    JsonNode claims = objectMapper.readTree(new String(decoded, StandardCharsets.UTF_8));

                    if (claims.has("tenantId")) {
                        tenantId = UUID.fromString(claims.get("tenantId").asText());
                    } else if (claims.has("tenant_id")) {
                        tenantId = UUID.fromString(claims.get("tenant_id").asText());
                    }

                    if (claims.has("branchId")) {
                        branchId = UUID.fromString(claims.get("branchId").asText());
                    } else if (claims.has("branch_id")) {
                        branchId = UUID.fromString(claims.get("branch_id").asText());
                    }

                    if (claims.has("userId")) {
                        userId = claims.get("userId").asText();
                    } else if (claims.has("sub")) {
                        userId = claims.get("sub").asText();
                    }
                }
            } catch (Exception ex) {
                log.warn("[KITCHEN WS AUTH] Could not parse claims from Bearer token: {}", ex.getMessage());
            }
        }

        if (tenantId == null && tenantHeader != null && !tenantHeader.isBlank()) {
            try {
                tenantId = UUID.fromString(tenantHeader);
            } catch (IllegalArgumentException ignored) {}
        }

        if (branchId == null && branchHeader != null && !branchHeader.isBlank()) {
            try {
                branchId = UUID.fromString(branchHeader);
            } catch (IllegalArgumentException ignored) {}
        }

        if (tenantId != null && branchId != null) {
            Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
            if (sessionAttributes != null) {
                sessionAttributes.put(SESSION_TENANT_ID, tenantId);
                sessionAttributes.put(SESSION_BRANCH_ID, branchId);
                if (userId != null) {
                    sessionAttributes.put(SESSION_USER_ID, userId);
                }
            }
            log.info("[KITCHEN WS AUTH] STOMP Client connected successfully: tenantId={}, branchId={}, userId={}",
                    tenantId, branchId, userId);
        } else {
            log.warn("[KITCHEN WS AUTH] Connection missing tenantId or branchId header/token");
        }
    }

    private void handleSubscribe(StompHeaderAccessor accessor) {
        String destination = accessor.getDestination();
        if (destination == null) {
            return;
        }

        Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
        if (sessionAttributes == null) {
            log.error("[KITCHEN WS AUTH] Subscribe denied: Session attributes empty for destination {}", destination);
            throw new AccessDeniedException("Unauthorized subscription: session attributes missing");
        }

        UUID sessionTenantId = (UUID) sessionAttributes.get(SESSION_TENANT_ID);
        UUID sessionBranchId = (UUID) sessionAttributes.get(SESSION_BRANCH_ID);

        if (sessionTenantId == null || sessionBranchId == null) {
            log.error("[KITCHEN WS AUTH] Subscribe denied: Session unauthenticated for destination {}", destination);
            throw new AccessDeniedException("Unauthorized subscription: authentication credentials missing");
        }

        Matcher matcher = TOPIC_PATTERN.matcher(destination);
        if (!matcher.matches()) {
            log.warn("[KITCHEN WS AUTH] Rejected subscription to non-whitelisted destination: {}", destination);
            throw new AccessDeniedException("Access denied: Invalid or unauthorized subscription destination");
        }

        try {
            UUID topicTenantId = UUID.fromString(matcher.group(1));
            UUID topicBranchId = UUID.fromString(matcher.group(2));

            if (!sessionTenantId.equals(topicTenantId) || !sessionBranchId.equals(topicBranchId)) {
                log.error("[KITCHEN WS SECURITY BREACH] Cross-tenant/branch eavesdropping blocked! Session=[{}/{}], Topic=[{}/{}]",
                        sessionTenantId, sessionBranchId, topicTenantId, topicBranchId);
                throw new AccessDeniedException("Access denied: You are not permitted to subscribe to this tenant/branch channel");
            }
        } catch (IllegalArgumentException e) {
            log.error("[KITCHEN WS AUTH] Malformed UUID in subscription topic: {}", destination);
            throw new AccessDeniedException("Invalid destination format");
        }
    }
}
