package com.bf.gateway.filter;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.bf.gateway.filter.dto.ErrorResponse;
import com.bf.gateway.security.AccessVerificationClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.config.HttpClientCustomizer;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Global Filter xác thực Bearer JWT tập trung tại API Gateway. Nhiệm vụ: 1. Bỏ qua xác thực cho các
 * route công khai (Whitelist: Auth login, refresh, docs, etc.) 2. Giải mã và thẩm định chữ ký JWT
 * qua JWKS (asymmetric RS256) 3. Verify request-bound revocation and scope through the Auth
 * PostgreSQL authority. 4. Xóa các header nội bộ và header định danh do client gửi lên. 5. Gắn
 * thông tin định danh từ JWT đã xác thực cùng 'X-Internal-Secret' vào request chuyển tiếp.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    private record VerifiedJwt(Jwt jwt, long deadline, long verifiedAt) {}

    private static final class AdmissionExpired extends RuntimeException {}

    private static final class DispatchGuard {
        final long deadline;
        final AtomicInteger phase = new AtomicInteger(); // pending, dispatched, expired
        final Sinks.One<Void> dispatched = Sinks.one();

        DispatchGuard(long deadline) {
            this.deadline = deadline;
        }

        void admit() {
            if (System.nanoTime() >= deadline || phase.get() == 2) {
                throw new AdmissionExpired();
            }
            if (phase.compareAndSet(0, 1)) {
                if (System.nanoTime() >= deadline) {
                    phase.set(2);
                    throw new AdmissionExpired();
                }
                dispatched.tryEmitEmpty();
            }
            if (phase.get() != 1 || System.nanoTime() >= deadline) {
                throw new AdmissionExpired();
            }
        }

        Mono<Void> monitor(Mono<Void> operation) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return Mono.error(new AdmissionExpired());
            }
            Mono<Void> waiting =
                    dispatched
                            .asMono()
                            .timeout(Duration.ofNanos(remaining))
                            .onErrorResume(
                                    TimeoutException.class,
                                    error ->
                                            phase.compareAndSet(0, 2)
                                                    ? Mono.error(new AdmissionExpired())
                                                    : Mono.empty())
                            .then(Mono.never());
            return Mono.firstWithSignal(operation, waiting);
        }
    }

    private static boolean admissionExpired(Throwable failure) {
        for (int depth = 0; failure != null && depth < 8; depth++, failure = failure.getCause()) {
            if (failure instanceof AdmissionExpired) {
                return true;
            }
        }
        return false;
    }

    @Bean
    HttpClientCustomizer admissionDispatchCustomizer() {
        return client ->
                client.doOnRequest(
                        (request, connection) ->
                                request.currentContextView()
                                        .<DispatchGuard>getOrEmpty(DispatchGuard.class)
                                        .ifPresent(DispatchGuard::admit));
    }

    public static final String HEADER_INTERNAL_SECRET = "X-Internal-Secret";
    public static final String HEADER_TENANT_ID = "X-Tenant-Id";
    public static final String HEADER_BRANCH_ID = "X-Branch-Id";
    public static final String HEADER_USER_ID = "X-User-Id";
    public static final String HEADER_USER_ROLE = "X-User-Role";
    public static final String HEADER_USER_NAME = "X-User-Name";
    public static final String BLACKLIST_PREFIX = "blacklist:token:";
    public static final String USER_REVOCATION_PREFIX = "blacklist:user:";
    public static final String TENANT_REVOCATION_PREFIX = "blacklist:tenant:";

    private static final PathPattern API = PathPatternParser.defaultInstance.parse("/api/**");
    private static final PathPattern LOGOUT =
            PathPatternParser.defaultInstance.parse("/api/v1/auth/logout");
    private static final Set<String> OWNER_MFA_PREAUTH_PATHS = Set.of(
            "/api/v1/auth/owner-mfa/login",
            "/api/v1/auth/owner-mfa/verify",
            "/api/v1/auth/owner-mfa/recovery",
            "/api/v1/auth/owner-mfa/re-enrollment",
            "/api/v1/auth/owner-mfa/re-enrollment/confirm");
    private static final List<PathPattern> WHITELIST_PATHS =
            List.of(
                            "/api/v1/auth/registration/**",
                            "/api/v1/auth/tenants/resolve",
                            "/api/v1/auth/staffs/login",
                            "/api/v1/auth/staffs/refresh",
                            "/api/v1/auth/refresh",
                            "/api/v1/auth/login",
                            "/api/v1/auth/forgot-password",
                            "/api/v1/auth/reset-password",
                            "/api/v1/auth/reset-password/validate",
                            "/api/v1/platform/auth/**",
                            "/.well-known/jwks.json",
                            "/api/v1/auth/.well-known/jwks.json",
                            "/v3/api-docs/**",
                            "/swagger-ui/**",
                            "/swagger-ui.html",
                            "/webjars/**")
                    .stream()
                    .map(PathPatternParser.defaultInstance::parse)
                    .toList();

    private final AccessVerificationClient verification;
    private final ReactiveJwtDecoder jwtDecoder;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${gateway.auth.enabled:true}")
    private boolean authEnabled;

    @Value("${gateway.internal-secret:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String internalSecretKey;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        PathContainer route = request.getPath().pathWithinApplication();
        String path = route.value();

        // 1. Cho phép đi thẳng nếu là CORS Preflight (OPTIONS)
        if (HttpMethod.OPTIONS.equals(request.getMethod())) {
            return chain.filter(exchange);
        }

        // 2. Cho phép đi thẳng nếu tính năng Auth bị tắt (cho môi trường test/dev)
        if (!authEnabled) {
            return chain.filter(exchange);
        }

        // 3. Nếu là route công khai (Whitelist) hoặc tài nguyên tĩnh ngoài /api
        boolean guest = HttpMethod.POST.equals(request.getMethod())
                && "/api/v1/orders/guest-entry".equals(request.getURI().getRawPath());
        if (guest || !API.matches(route) || isWhitelisted(route, request.getMethod())) {
            // Header Sanitization: Loại bỏ các header người dùng và secret giả mạo từ client.
            // Ngoại lệ: Giữ lại X-Tenant-Id và X-Branch-Id cho route đăng nhập nhân viên
            // (/api/v1/auth/staffs/login)
            // vì nhân viên xác thực bằng username + PIN cần ngữ cảnh tenant để phân biệt tài khoản
            // theo từng quán.
            boolean isStaffLogin = "/api/v1/auth/staffs/login".equals(path);
            ServerHttpRequest sanitizedRequest =
                    request.mutate()
                            .headers(
                                    h -> {
                                        h.remove(HEADER_INTERNAL_SECRET);
                                        if (guest) {
                                            h.remove("Authorization");
                                            h.remove("Cookie");
                                            h.set(HEADER_INTERNAL_SECRET, internalSecretKey);
                                        }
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
            log.warn(
                    "[AUTH GATEWAY] Missing or invalid Authorization header on protected path: {}",
                    path);
            return writeUnauthorizedResponse(
                    exchange,
                    "Missing or malformed Authorization header. Expected 'Bearer <token>'",
                    path);
        }

        String token = authHeader.substring(7).trim();
        if (token.isEmpty()) {
            log.warn("[AUTH GATEWAY] Empty Bearer token on protected path: {}", path);
            return writeUnauthorizedResponse(exchange, "Bearer token must not be empty", path);
        }

        AtomicLong decodedAt = new AtomicLong();
        long started = System.nanoTime();
        return jwtDecoder
                .decode(token)
                .timeout(Duration.ofMillis(250))
                .flatMap(
                        jwt -> {
                            decodedAt.set(System.nanoTime());
                            if (jwt.getClaimAsString("tenant_id") == null
                                    && !isPlatformAdmin(jwt)) {
                                return writeUnauthorizedResponse(
                                                exchange, "Token missing 'tenant_id' claim", path)
                                        .then(Mono.<VerifiedJwt>empty());
                            }
                            return verification
                                    .verifyUntil(token, request.getMethod().name(), path)
                                    .map(
                                            deadline ->
                                                    new VerifiedJwt(
                                                            jwt, deadline, System.nanoTime()));
                        })
                .onErrorResume(
                        error -> {
                            if (error instanceof BadJwtException) {
                                return writeUnauthorizedResponse(
                                                exchange, "Invalid or expired token", path)
                                        .then(Mono.empty());
                            }
                            int status =
                                    error instanceof AccessVerificationClient.Denied denied
                                            ? denied.status()
                                            : 503;
                            if (status == 503) {
                                long decoded = decodedAt.get();
                                String stage = decoded == 0 ? "jwt_decode" : "access_verify";
                                logAdmissionUnavailable(exchange, stage, started, decoded, 0);
                            }
                            return reject(exchange, status, path).then(Mono.empty());
                        })
                .flatMap(
                        verified -> {
                            long deadline =
                                    Math.min(
                                            verified.deadline(),
                                            started + TimeUnit.SECONDS.toNanos(1));
                            if (System.nanoTime() >= deadline) {
                                logAdmissionUnavailable(
                                        exchange,
                                        "before_dispatch",
                                        started,
                                        decodedAt.get(),
                                        verified.verifiedAt());
                                return reject(exchange, 503, path);
                            }
                            ServerHttpRequest forwarded = forwardedRequest(request, verified.jwt());
                            DispatchGuard guard = new DispatchGuard(deadline);
                            return guard.monitor(
                                            Mono.defer(
                                                            () ->
                                                                    chain.filter(
                                                                            exchange.mutate()
                                                                                    .request(
                                                                                            forwarded)
                                                                                    .build()))
                                                    .contextWrite(
                                                            context ->
                                                                    context.put(
                                                                            DispatchGuard.class,
                                                                            guard)))
                                    .onErrorResume(
                                            JwtAuthGlobalFilter::admissionExpired,
                                            error -> {
                                                logAdmissionUnavailable(
                                                        exchange,
                                                        "dispatch",
                                                        started,
                                                        decodedAt.get(),
                                                        verified.verifiedAt());
                                                return reject(exchange, 503, path);
                                            });
                        });
    }

    private boolean isPlatformAdmin(Jwt jwt) {
        return "SUPER_ADMIN".equals(jwt.getClaimAsString("role"))
                && Boolean.TRUE.equals(jwt.getClaimAsBoolean("is_platform_admin"))
                && !Boolean.TRUE.equals(jwt.getClaimAsBoolean("is_support_access"));
    }

    private ServerHttpRequest forwardedRequest(ServerHttpRequest request, Jwt jwt) {
        String tenantId = jwt.getClaimAsString("tenant_id");
        String branchId = jwt.getClaimAsString("branch_id");
        String role = jwt.getClaimAsString("role");
        return request.mutate()
                .headers(
                        headers -> {
                            headers.remove(HEADER_INTERNAL_SECRET);
                            headers.remove(HEADER_TENANT_ID);
                            headers.remove(HEADER_BRANCH_ID);
                            headers.remove(HEADER_USER_ID);
                            headers.remove(HEADER_USER_ROLE);
                            headers.remove(HEADER_USER_NAME);
                            headers.set(HEADER_INTERNAL_SECRET, internalSecretKey);
                            headers.set(HEADER_USER_ID, jwt.getSubject());
                            headers.set(HEADER_USER_ROLE, role == null ? "" : role);
                            headers.set(HEADER_BRANCH_ID, branchId == null ? "" : branchId);
                            if (tenantId != null) {
                                headers.set(HEADER_TENANT_ID, tenantId);
                            }
                            String name = jwt.getClaimAsString("full_name");
                            headers.set(HEADER_USER_NAME, name == null ? "" : name);
                        })
                .build();
    }

    private void logAdmissionUnavailable(
            ServerWebExchange exchange,
            String stage,
            long started,
            long decodedAt,
            long verifiedAt) {
        long now = System.nanoTime();
        long jwtMillis =
                TimeUnit.NANOSECONDS.toMillis((decodedAt == 0 ? now : decodedAt) - started);
        Long verifyMillis =
                decodedAt == 0
                        ? null
                        : TimeUnit.NANOSECONDS.toMillis(
                                (verifiedAt == 0 ? now : verifiedAt) - decodedAt);
        Long dispatchMillis =
                verifiedAt == 0 ? null : TimeUnit.NANOSECONDS.toMillis(now - verifiedAt);
        Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
        log.warn(
                "event=gateway_admission_unavailable route={} stage={} jwt_ms={} verify_ms={}"
                        + " dispatch_ms={}",
                route == null ? "unknown" : route.getId(),
                stage,
                jwtMillis,
                verifyMillis,
                dispatchMillis);
    }

    private Mono<Void> reject(ServerWebExchange exchange, int status, String path) {
        if (status == 401) {
            return writeUnauthorizedResponse(
                    exchange, "Invalid or revoked access credential", path);
        }
        if (status == 403) {
            return writeForbiddenResponse(exchange, "Access scope or status forbidden", path);
        }
        exchange.getResponse().setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        exchange.getResponse().getHeaders().set("Cache-Control", "no-store");
        byte[] body;
        try {
            body =
                    objectMapper.writeValueAsBytes(
                            ErrorResponse.of(
                                    503,
                                    "Service Unavailable",
                                    "Access authority unavailable",
                                    path));
        } catch (JsonProcessingException serialization) {
            return Mono.error(serialization);
        }
        return exchange.getResponse()
                .writeWith(Mono.just(exchange.getResponse().bufferFactory().wrap(body)));
    }

    private boolean isWhitelisted(PathContainer path, HttpMethod method) {
        return (HttpMethod.POST.equals(method)
                        && (LOGOUT.matches(path) || OWNER_MFA_PREAUTH_PATHS.contains(path.value())))
                || WHITELIST_PATHS.stream().anyMatch(pattern -> pattern.matches(path));
    }

    private Mono<Void> writeUnauthorizedResponse(
            ServerWebExchange exchange, String message, String path) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ErrorResponse errorResponse =
                ErrorResponse.of(
                        HttpStatus.UNAUTHORIZED.value(),
                        HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                        message,
                        path);

        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(errorResponse);
        } catch (JsonProcessingException e) {
            bytes =
                    ("{\"status\":401,\"error\":\"Unauthorized\",\"message\":\"" + message + "\"}")
                            .getBytes(StandardCharsets.UTF_8);
        }

        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    private Mono<Void> writeForbiddenResponse(
            ServerWebExchange exchange, String message, String path) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.FORBIDDEN);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ErrorResponse errorResponse =
                ErrorResponse.of(
                        HttpStatus.FORBIDDEN.value(),
                        HttpStatus.FORBIDDEN.getReasonPhrase(),
                        message,
                        path);

        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(errorResponse);
        } catch (JsonProcessingException e) {
            bytes =
                    ("{\"status\":403,\"error\":\"Forbidden\",\"message\":\"" + message + "\"}")
                            .getBytes(StandardCharsets.UTF_8);
        }

        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 2;
    }
}
