package com.bf.kitchen.websocket;

import com.bf.kitchen.repository.StaffPrepAreaAssignmentRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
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
 * WebSocket STOMP Interceptor for Kitchen KDS / POS (US-10, QĐ-11):
 * - CONNECT: Extract & store tenantId, branchId, userId, role from JWT or headers.
 * - SUBSCRIBE: Restrict subscription strictly to /topic/tenants/{tenantId}/branches/{branchId}/**
 *   and enforce QĐ-11 station assignment for KITCHEN role subscribing to /prep-areas/{prepAreaId}.
 */
@Component
@Slf4j
public class KitchenWebSocketAuthChannelInterceptor implements ChannelInterceptor {

    public static final String SESSION_TENANT_ID = "SESSION_TENANT_ID";
    public static final String SESSION_BRANCH_ID = "SESSION_BRANCH_ID";
    public static final String SESSION_USER_ID = "SESSION_USER_ID";
    public static final String SESSION_ROLE = "SESSION_ROLE";

    private static final Pattern TOPIC_PATTERN = Pattern.compile(
            "^/topic/tenants/([0-9a-fA-F\\-]+)/branches/([0-9a-fA-F\\-]+)/(.*)$");
    private static final Pattern PREP_AREA_SUBTOPIC_PATTERN = Pattern.compile(
            "^prep-areas/([0-9a-fA-F\\-]+)$");

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final StaffPrepAreaAssignmentRepository staffAssignmentRepository;

    public KitchenWebSocketAuthChannelInterceptor() {
        this(null);
    }

    @Autowired
    public KitchenWebSocketAuthChannelInterceptor(
            @Autowired(required = false) StaffPrepAreaAssignmentRepository staffAssignmentRepository) {
        this.staffAssignmentRepository = staffAssignmentRepository;
    }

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
        String roleHeader = accessor.getFirstNativeHeader("X-User-Role");
        String authHeader = accessor.getFirstNativeHeader("Authorization");

        UUID tenantId = null;
        UUID branchId = null;
        String userId = userHeader;
        String role = roleHeader;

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

                    if (claims.has("role")) {
                        role = claims.get("role").asText();
                    } else if (claims.has("roles") && claims.get("roles").isArray() && !claims.get("roles").isEmpty()) {
                        role = claims.get("roles").get(0).asText();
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
                if (role != null) {
                    sessionAttributes.put(SESSION_ROLE, normalizeRole(role));
                }
            }
            log.info("[KITCHEN WS AUTH] STOMP Client connected successfully: tenantId={}, branchId={}, userId={}, role={}",
                    tenantId, branchId, userId, role);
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
            String subTopic = matcher.group(3);

            if (!sessionTenantId.equals(topicTenantId) || !sessionBranchId.equals(topicBranchId)) {
                log.error("[KITCHEN WS SECURITY BREACH] Cross-tenant/branch eavesdropping blocked! Session=[{}/{}], Topic=[{}/{}]",
                        sessionTenantId, sessionBranchId, topicTenantId, topicBranchId);
                throw new AccessDeniedException("Access denied: You are not permitted to subscribe to this tenant/branch channel");
            }

            // QĐ-11: Enforce station assignment when a KITCHEN role subscribes to a specific prep-area topic
            String sessionRole = (String) sessionAttributes.get(SESSION_ROLE);
            if ("KITCHEN".equals(sessionRole) && staffAssignmentRepository != null) {
                Matcher prepMatcher = PREP_AREA_SUBTOPIC_PATTERN.matcher(subTopic);
                if (prepMatcher.matches()) {
                    UUID targetPrepAreaId = UUID.fromString(prepMatcher.group(1));
                    String userIdStr = (String) sessionAttributes.get(SESSION_USER_ID);
                    if (userIdStr == null || userIdStr.isBlank()) {
                        throw new AccessDeniedException("Access denied: KITCHEN station subscription requires userId");
                    }
                    UUID userId = UUID.fromString(userIdStr);
                    boolean assigned = staffAssignmentRepository.existsByBranchIdAndUserIdAndPrepAreaId(
                            sessionBranchId, userId, targetPrepAreaId);
                    if (!assigned) {
                        log.warn("[KITCHEN WS QĐ-11] Denied user {} subscribing to unassigned prepArea {}",
                                userId, targetPrepAreaId);
                        throw new AccessDeniedException("Access denied: You are not assigned to this prep area");
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            log.error("[KITCHEN WS AUTH] Malformed UUID in subscription topic: {}", destination);
            throw new AccessDeniedException("Invalid destination format");
        }
    }

    private String normalizeRole(String role) {
        String upper = role.trim().toUpperCase();
        return upper.startsWith("ROLE_") ? upper.substring(5) : upper;
    }
}
