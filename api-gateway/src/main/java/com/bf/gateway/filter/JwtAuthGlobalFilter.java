package com.bf.gateway.filter;

import com.bf.gateway.filter.dto.ErrorResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

/**
 * Global Filter xác thực Bearer JWT tập trung tại API Gateway.
 * Nhiệm vụ:
 * 1. Bỏ qua xác thực cho các route công khai (Whitelist: Auth login, refresh, docs, etc.)
 * 2. Giải mã và thẩm định chữ ký JWT qua JWKS (asymmetric RS256)
 * 3. Kiểm tra Redis Blacklist xem token đơn lẻ (jti), phiên người dùng (userId) hay gian hàng (tenantId) đã bị thu hồi chưa
 * 4. Header Sanitization: Xóa bỏ các header giả mạo 'X-Internal-Secret', 'X-Tenant-Id', 'X-Branch-Id', 'X-User-Id', 'X-User-Role' do Client tự gửi lên
 * 5. Header Enrichment: Bóc tách 'tenant_id', 'branch_id', 'user_id', 'role' từ JWT claims đã xác thực và đính kèm 'X-Internal-Secret' vào downstream request.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    public static final String HEADER_INTERNAL_SECRET = "X-Internal-Secret";
    public static final String HEADER_TENANT_ID = "X-Tenant-Id";
    public static final String HEADER_BRANCH_ID = "X-Branch-Id";
    public static final String HEADER_USER_ID = "X-User-Id";
    public static final String HEADER_USER_ROLE = "X-User-Role";
    public static final String HEADER_USER_NAME = "X-User-Name";
    public static final String BLACKLIST_PREFIX = "blacklist:token:";
    public static final String USER_REVOCATION_PREFIX = "blacklist:user:";
    public static final String TENANT_REVOCATION_PREFIX = "blacklist:tenant:";

    private static final List<String> WHITELIST_PATHS = List.of(
            "/api/v1/auth/registration/**",
            "/api/v1/auth/tenants/resolve",
            "/api/v1/auth/staffs/login",
            "/api/v1/auth/login",
            "/api/v1/auth/forgot-password",
            "/api/v1/auth/reset-password",
            "/api/v1/auth/reset-password/validate",
            "/api/v1/auth/logout",
            "/api/v1/platform/auth/**",
            "/.well-known/jwks.json",
            "/api/v1/auth/.well-known/jwks.json",
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/webjars/**"
    );

    private final ReactiveJwtDecoder jwtDecoder;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    @Value("${gateway.auth.enabled:true}")
    private boolean authEnabled;

    @Value("${gateway.internal-secret:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String internalSecretKey;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();

        // 1. Cho phép đi thẳng nếu là CORS Preflight (OPTIONS)
        if (HttpMethod.OPTIONS.equals(request.getMethod())) {
            return chain.filter(exchange);
        }

        // 2. Cho phép đi thẳng nếu tính năng Auth bị tắt (cho môi trường test/dev)
        if (!authEnabled) {
            return chain.filter(exchange);
        }

        // 3. Nếu là route công khai (Whitelist) hoặc tài nguyên tĩnh ngoài /api
        if (!path.startsWith("/api/") || isWhitelisted(path)) {
            // Header Sanitization: Loại bỏ các header người dùng và secret giả mạo từ client.
            // Ngoại lệ: Giữ lại X-Tenant-Id và X-Branch-Id cho route đăng nhập nhân viên (/api/v1/auth/staffs/login)
            // vì nhân viên xác thực bằng username + PIN cần ngữ cảnh tenant để phân biệt tài khoản theo từng quán.
            boolean isStaffLogin = "/api/v1/auth/staffs/login".equals(path);
            ServerHttpRequest sanitizedRequest = request.mutate()
                    .headers(h -> {
                        h.remove(HEADER_INTERNAL_SECRET);
                        if (!isStaffLogin) {
                            h.remove(HEADER_TENANT_ID);
                            h.remove(HEADER_BRANCH_ID);
                        }
                        h.remove(HEADER_USER_ID);
                        h.remove(HEADER_USER_ROLE);
                        h.remove(HEADER_USER_NAME);
                    })
                    .build();
            return chain.filter(exchange.mutate().request(sanitizedRequest).build());
        }

        // 4. Tuyến đường được bảo vệ: Bắt buộc phải có Authorization: Bearer <token>
        String authHeader = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            log.warn("[AUTH GATEWAY] Missing or invalid Authorization header on protected path: {}", path);
            return writeUnauthorizedResponse(exchange, "Missing or malformed Authorization header. Expected 'Bearer <token>'", path);
        }

        String token = authHeader.substring(7).trim();
        if (token.isEmpty()) {
            log.warn("[AUTH GATEWAY] Empty Bearer token on protected path: {}", path);
            return writeUnauthorizedResponse(exchange, "Bearer token must not be empty", path);
        }

        // 5. Xác thực và giải mã chữ ký JWT qua JWKS
        return jwtDecoder.decode(token)
                .flatMap(jwt -> {
                    String jti = jwt.getId();
                    String userId = jwt.getSubject();
                    Instant issuedAt = jwt.getIssuedAt();
                    Mono<Boolean> isRevokedMono = Mono.just(false);

                    // Kiểm tra Redis Blacklist xem token đã bị thu hồi đơn lẻ (Logout) chưa qua jti
                    if (redisTemplate != null && jti != null && !jti.isBlank()) {
                        isRevokedMono = redisTemplate.hasKey(BLACKLIST_PREFIX + jti)
                                .onErrorReturn(false);
                    }

                    return isRevokedMono.flatMap(isRevoked -> {
                        if (Boolean.TRUE.equals(isRevoked)) {
                            log.warn("[AUTH GATEWAY] Blocked revoked token with jti: {}", jti);
                            return writeUnauthorizedResponse(exchange, "Authentication token has been revoked (logged out)", path);
                        }

                        // Kiểm tra thu hồi toàn bộ phiên của User (đổi mật khẩu hoặc admin revoke)
                        Mono<Boolean> isUserRevokedMono = Mono.just(false);
                        if (redisTemplate != null && userId != null && !userId.isBlank() && issuedAt != null) {
                            isUserRevokedMono = redisTemplate.opsForValue().get(USER_REVOCATION_PREFIX + userId + ":revoked_at")
                                    .map(revokedAtStr -> {
                                        try {
                                            long revokedAtEpoch = Long.parseLong(revokedAtStr);
                                            return issuedAt.getEpochSecond() <= revokedAtEpoch;
                                        } catch (NumberFormatException e) {
                                            return false;
                                        }
                                    })
                                    .defaultIfEmpty(false)
                                    .onErrorReturn(false);
                        }

                        return isUserRevokedMono.flatMap(isUserRevoked -> {
                            if (Boolean.TRUE.equals(isUserRevoked)) {
                                log.warn("[AUTH GATEWAY] Blocked revoked session for userId: {} (password reset/revocation)", userId);
                                return writeUnauthorizedResponse(exchange, "Authentication token has been revoked due to password change", path);
                            }

                            String tenantId = jwt.getClaimAsString("tenant_id");
                            String branchId = jwt.getClaimAsString("branch_id");
                            String role = jwt.getClaimAsString("role");
                            Boolean isPlatformAdmin = jwt.getClaimAsBoolean("is_platform_admin");
                            String fullName = jwt.getClaimAsString("full_name");
                            String username = jwt.getClaimAsString("username");
                            String userName = (fullName != null && !fullName.isBlank())
                                    ? fullName.trim()
                                    : (username != null && !username.isBlank() ? username.trim() : "");

                            if ((tenantId == null || tenantId.isBlank()) && !Boolean.TRUE.equals(isPlatformAdmin) && !"SUPER_ADMIN".equals(role)) {
                                log.warn("[AUTH GATEWAY] Token missing required 'tenant_id' claim. Subject: {}", jwt.getSubject());
                                return writeUnauthorizedResponse(exchange, "Invalid authentication token: missing 'tenant_id' claim", path);
                            }

                            // Kiểm tra thu hồi toàn bộ phiên của Tenant (khi Tenant bị khóa trên toàn nền tảng)
                            Mono<Boolean> isTenantRevokedMono = Mono.just(false);
                            if (redisTemplate != null && tenantId != null && !tenantId.isBlank() && issuedAt != null) {
                                var ops = redisTemplate.opsForValue();
                                if (ops != null) {
                                    Mono<String> getMono = ops.get(TENANT_REVOCATION_PREFIX + tenantId + ":revoked_at");
                                    if (getMono != null) {
                                        isTenantRevokedMono = getMono
                                                .map(revokedAtStr -> {
                                                    try {
                                                        long revokedAtEpoch = Long.parseLong(revokedAtStr);
                                                        return issuedAt.getEpochSecond() <= revokedAtEpoch;
                                                    } catch (NumberFormatException e) {
                                                        return false;
                                                    }
                                                })
                                                .defaultIfEmpty(false)
                                                .onErrorReturn(false);
                                    }
                                }
                            }

                            return isTenantRevokedMono.flatMap(isTenantRevoked -> {
                                if (Boolean.TRUE.equals(isTenantRevoked)) {
                                    log.warn("[AUTH GATEWAY] Blocked request for locked tenantId: {}", tenantId);
                                    return writeForbiddenResponse(exchange, "Store is currently suspended by platform administration", path);
                                }

                                // 6. Header Sanitization & Enrichment:
                                // Xóa sạch các header do client tự gửi lên và gán lại bằng dữ liệu chuẩn từ JWT kèm X-Internal-Secret
                                ServerHttpRequest.Builder reqBuilder = request.mutate()
                                        .headers(h -> {
                                            h.remove(HEADER_INTERNAL_SECRET);
                                            h.remove(HEADER_TENANT_ID);
                                            h.remove(HEADER_BRANCH_ID);
                                            h.remove(HEADER_USER_ID);
                                            h.remove(HEADER_USER_ROLE);
                                            h.remove(HEADER_USER_NAME);
                                        })
                                        .header(HEADER_INTERNAL_SECRET, internalSecretKey)
                                        .header(HEADER_BRANCH_ID, branchId != null ? branchId : "")
                                        .header(HEADER_USER_ID, userId != null ? userId : "")
                                        .header(HEADER_USER_ROLE, role != null ? role : "")
                                        .header(HEADER_USER_NAME, userName);

                                if (tenantId != null && !tenantId.isBlank()) {
                                    reqBuilder.header(HEADER_TENANT_ID, tenantId);
                                }

                                ServerHttpRequest mutatedRequest = reqBuilder.build();

                                log.debug("[AUTH GATEWAY] Successfully authenticated user: '{}', role: '{}', tenant: '{}', branch: '{}' for path: {}",
                                        userId, role, tenantId, branchId, path);

                                return chain.filter(exchange.mutate().request(mutatedRequest).build());
                            });
                        });
                    });
                })
                .onErrorResume(e -> e instanceof org.springframework.security.oauth2.jwt.JwtException || e instanceof IllegalArgumentException, e -> {
                    log.warn("[AUTH GATEWAY] Token verification failed on path {}: {}", path, e.getMessage());
                    return writeUnauthorizedResponse(exchange, "Invalid or expired token: " + e.getMessage(), path);
                });
    }

    private boolean isWhitelisted(String path) {
        for (String pattern : WHITELIST_PATHS) {
            if (pathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    private Mono<Void> writeUnauthorizedResponse(ServerWebExchange exchange, String message, String path) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ErrorResponse errorResponse = ErrorResponse.of(
                HttpStatus.UNAUTHORIZED.value(),
                HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                message,
                path
        );

        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(errorResponse);
        } catch (JsonProcessingException e) {
            bytes = ("{\"status\":401,\"error\":\"Unauthorized\",\"message\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8);
        }

        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    private Mono<Void> writeForbiddenResponse(ServerWebExchange exchange, String message, String path) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.FORBIDDEN);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ErrorResponse errorResponse = ErrorResponse.of(
                HttpStatus.FORBIDDEN.value(),
                HttpStatus.FORBIDDEN.getReasonPhrase(),
                message,
                path
        );

        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(errorResponse);
        } catch (JsonProcessingException e) {
            bytes = ("{\"status\":403,\"error\":\"Forbidden\",\"message\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8);
        }

        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 2;
    }
}
