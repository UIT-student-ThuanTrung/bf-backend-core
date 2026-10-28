package com.bf.table.config;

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
 * Interceptor an ninh kiểm soát kết nối và đăng ký kênh STOMP theo tiêu chuẩn AC-06:
 * - Khi CONNECT: Trích xuất và xác thực định danh (tenantId, branchId, userId).
 * - Khi SUBSCRIBE: Ngăn chặn tuyệt đối hành vi nghe lén kênh của Tenant hoặc Branch khác.
 */
@Component
@Slf4j
public class WebSocketAuthChannelInterceptor implements ChannelInterceptor {

    public static final String SESSION_TENANT_ID = "SESSION_TENANT_ID";
    public static final String SESSION_BRANCH_ID = "SESSION_BRANCH_ID";
    public static final String SESSION_USER_ID = "SESSION_USER_ID";

    // Regex topic chuẩn: /topic/tenants/{tenantId}/branches/{branchId}/tables
    private static final Pattern TABLE_TOPIC_PATTERN = Pattern.compile(
            "^/topic/tenants/([0-9a-fA-F\\-]+)/branches/([0-9a-fA-F\\-]+)/tables.*$");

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

        // Ưu tiên trích xuất từ JWT token nếu có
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
                log.warn("[STOMP AUTH] Could not parse claims from Bearer token: {}", ex.getMessage());
            }
        }

        // Fallback từ các Header tường minh nếu có
        if (tenantId == null && tenantHeader != null && !tenantHeader.isBlank()) {
            try {
                tenantId = UUID.fromString(tenantHeader.trim());
            } catch (IllegalArgumentException ignored) {}
        }

        if (branchId == null && branchHeader != null && !branchHeader.isBlank()) {
            try {
                branchId = UUID.fromString(branchHeader.trim());
            } catch (IllegalArgumentException ignored) {}
        }

        Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
        if (sessionAttributes != null) {
            if (tenantId != null) {
                sessionAttributes.put(SESSION_TENANT_ID, tenantId);
            }
            if (branchId != null) {
                sessionAttributes.put(SESSION_BRANCH_ID, branchId);
            }
            if (userId != null) {
                sessionAttributes.put(SESSION_USER_ID, userId);
            }
        }

        log.info("[STOMP AUTH] Client connected: user={}, tenant={}, branch={}", userId, tenantId, branchId);
    }

    private void handleSubscribe(StompHeaderAccessor accessor) {
        String destination = accessor.getDestination();
        if (destination == null) {
            return;
        }

        Matcher matcher = TABLE_TOPIC_PATTERN.matcher(destination);
        if (!matcher.matches()) {
            // Không phải topic bàn ăn, cho phép qua
            return;
        }

        String topicTenantIdStr = matcher.group(1);
        String topicBranchIdStr = matcher.group(2);

        Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
        UUID sessionTenantId = sessionAttributes != null ? (UUID) sessionAttributes.get(SESSION_TENANT_ID) : null;
        UUID sessionBranchId = sessionAttributes != null ? (UUID) sessionAttributes.get(SESSION_BRANCH_ID) : null;

        if (sessionTenantId == null || sessionBranchId == null) {
            log.warn("[STOMP SECURITY] Denied subscription to {}: Missing authenticated tenant or branch context in session", destination);
            throw new AccessDeniedException("Từ chối truy cập: Phiên kết nối thiếu định danh Gian hàng hoặc Chi nhánh hợp lệ.");
        }

        UUID topicTenantId;
        UUID topicBranchId;
        try {
            topicTenantId = UUID.fromString(topicTenantIdStr);
            topicBranchId = UUID.fromString(topicBranchIdStr);
        } catch (IllegalArgumentException ex) {
            throw new AccessDeniedException("Địa chỉ kênh (Topic) không hợp lệ.");
        }

        // AC-06: Kiểm tra nghiêm ngặt phân lập Tenant và Branch
        if (!sessionTenantId.equals(topicTenantId) || !sessionBranchId.equals(topicBranchId)) {
            log.warn("[STOMP SECURITY] Blocked unauthorized subscription! Session(tenant={}, branch={}) tried to subscribe Topic(tenant={}, branch={})",
                    sessionTenantId, sessionBranchId, topicTenantId, topicBranchId);
            throw new AccessDeniedException("Truy cập kênh bị từ chối: Bạn không có quyền theo dõi sơ đồ bàn của Gian hàng/Chi nhánh này (AC-06).");
        }

        log.debug("[STOMP SECURITY] Approved subscription to {}", destination);
    }
}
