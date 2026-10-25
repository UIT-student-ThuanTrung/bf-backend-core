# Chi Tiết Mã Nguồn: `JwtAuthGlobalFilter.java`

> **Đường dẫn tệp:** [`api-gateway/src/main/java/com/bf/gateway/filter/JwtAuthGlobalFilter.java`](file:///d:/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/filter/JwtAuthGlobalFilter.java)  
> **Module:** `api-gateway`  
> **Thành phần:** Global Filter (Spring Cloud Gateway WebFlux)  
> **Vai trò:** Chốt chặn vành đai bảo mật đầu tiên (Security Perimeter). Xác thực chữ ký số RS256 của JWT Token qua JWKS của `auth-service`, kiểm tra danh sách đen thu hồi token qua Redis Blacklist (`jti`), tước bỏ các header giả mạo từ client (Header Sanitization) và đính kèm `X-Internal-Secret` cùng dữ liệu sạch vào downstream request (Header Enrichment).

---

## 1. Khai Báo Lớp & Các Thuộc Tính

```java
@Slf4j
@Component
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    public static final String HEADER_INTERNAL_SECRET = "X-Internal-Secret";
    public static final String HEADER_TENANT_ID = "X-Tenant-Id";
    public static final String HEADER_USER_ID = "X-User-Id";
    public static final String HEADER_USER_ROLE = "X-User-Role";
    public static final String BLACKLIST_PREFIX = "blacklist:token:";

    private static final List<String> WHITELIST_PATHS = List.of(
            "/api/v1/auth/registration/**",
            "/api/v1/auth/tenants/resolve",
            "/api/v1/auth/staffs/login",
            "/api/v1/auth/logout",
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
```

### Giải thích chi tiết:
* `@Slf4j`: Cung cấp logger của SLF4J để ghi log phục vụ kiểm toán (audit) và gỡ lỗi (debug).
* `@Component`: Khai báo Bean Spring để Spring Cloud Gateway tự động quét và đưa vào chuỗi Global Filter.
* `HEADER_INTERNAL_SECRET = "X-Internal-Secret"`: Khóa bắt tay bí mật dùng chung giữa Gateway và Microservices nhằm chống bypass và giả mạo header.
* `BLACKLIST_PREFIX = "blacklist:token:"`: Tiền tố khóa trong Redis lưu trữ danh sách các token đã đăng xuất (Logout) theo claim `jti`.
* `WHITELIST_PATHS`: Danh sách các mẫu đường dẫn công khai (Public Routes) không bắt buộc kiểm tra Bearer Token:
  * Đăng ký tài khoản chủ quán và tạo gian hàng (`/api/v1/auth/registration/**`).
  * Kiểm tra mã định danh gian hàng trên máy POS/KDS (`/api/v1/auth/tenants/resolve`).
  * Đăng nhập nhân viên bằng mã PIN 4 số (`/api/v1/auth/staffs/login`).
  * Đăng xuất tài khoản và thu hồi token (`/api/v1/auth/logout`).
  * Công khai khóa công khai RSA JWKS (`/.well-known/jwks.json`).
  * Tài liệu OpenAPI/Swagger UI.
* `ReactiveStringRedisTemplate redisTemplate`: Client Redis bất đồng bộ non-blocking dùng để kiểm tra blacklist `jti` tức thì.

---

## 2. Hàm `filter(ServerWebExchange exchange, GatewayFilterChain chain)`

```java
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
            // Header Sanitization: Loại bỏ các header người dùng và secret giả mạo từ client
            ServerHttpRequest sanitizedRequest = request.mutate()
                    .headers(h -> {
                        h.remove(HEADER_INTERNAL_SECRET);
                        h.remove(HEADER_TENANT_ID);
                        h.remove(HEADER_USER_ID);
                        h.remove(HEADER_USER_ROLE);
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
                    Mono<Boolean> isRevokedMono = Mono.just(false);

                    // Kiểm tra Redis Blacklist xem token đã bị thu hồi (Logout) chưa
                    if (redisTemplate != null && jti != null && !jti.isBlank()) {
                        isRevokedMono = redisTemplate.hasKey(BLACKLIST_PREFIX + jti)
                                .onErrorReturn(false);
                    }

                    return isRevokedMono.flatMap(isRevoked -> {
                        if (Boolean.TRUE.equals(isRevoked)) {
                            log.warn("[AUTH GATEWAY] Blocked revoked token with jti: {}", jti);
                            return writeUnauthorizedResponse(exchange, "Authentication token has been revoked (logged out)", path);
                        }

                        String tenantId = jwt.getClaimAsString("tenant_id");
                        if (tenantId == null || tenantId.isBlank()) {
                            log.warn("[AUTH GATEWAY] Token missing required 'tenant_id' claim. Subject: {}", jwt.getSubject());
                            return writeUnauthorizedResponse(exchange, "Invalid authentication token: missing 'tenant_id' claim", path);
                        }

                        String userId = jwt.getSubject();
                        String role = jwt.getClaimAsString("role");

                        // 6. Header Sanitization & Enrichment:
                        // Xóa sạch các header do client tự gửi lên và gán lại bằng dữ liệu chuẩn từ JWT kèm X-Internal-Secret
                        ServerHttpRequest mutatedRequest = request.mutate()
                                .headers(h -> {
                                    h.remove(HEADER_INTERNAL_SECRET);
                                    h.remove(HEADER_TENANT_ID);
                                    h.remove(HEADER_USER_ID);
                                    h.remove(HEADER_USER_ROLE);
                                })
                                .header(HEADER_INTERNAL_SECRET, internalSecretKey)
                                .header(HEADER_TENANT_ID, tenantId)
                                .header(HEADER_USER_ID, userId != null ? userId : "")
                                .header(HEADER_USER_ROLE, role != null ? role : "")
                                .build();

                        log.debug("[AUTH GATEWAY] Successfully authenticated user: '{}', role: '{}', tenant: '{}' for path: {}",
                                userId, role, tenantId, path);

                        return chain.filter(exchange.mutate().request(mutatedRequest).build());
                    });
                })
                .onErrorResume(e -> {
                    log.warn("[AUTH GATEWAY] Token verification failed on path {}: {}", path, e.getMessage());
                    return writeUnauthorizedResponse(exchange, "Invalid or expired token: " + e.getMessage(), path);
                });
    }
```

### Giải thích các bước mấu chốt:
1. **Header Sanitization trên route công khai:** Kể cả khi gọi API public như đăng ký, nếu client cố tình gửi `X-Internal-Secret` hay `X-User-Id` thì Gateway vẫn xóa sạch để phòng ngừa tấn công đánh lừa downstream service.
2. **Kiểm tra Redis Blacklist (`jti`):** Sau khi xác thực chữ ký RS256 hợp lệ, Gateway kiểm tra key `blacklist:token:<jti>` trên Redis. Nếu token đã bị đăng xuất, trả ngay HTTP 401 `"Authentication token has been revoked (logged out)"`.
3. **Đóng dấu chữ ký bắt tay `X-Internal-Secret`:** Khi và chỉ khi Token hợp lệ và chưa bị thu hồi, Gateway mới đính kèm `X-Internal-Secret: bf-internal-secret-token-2026` vào request để downstream microservices tin tưởng.

---

## 3. Hàm `isWhitelisted(String path)`

```java
    private boolean isWhitelisted(String path) {
        for (String pattern : WHITELIST_PATHS) {
            if (pathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }
```

---

## 4. Hàm `writeUnauthorizedResponse(ServerWebExchange exchange, String message, String path)`

```java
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
```

---

## 5. Hàm `getOrder()`

```java
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 2;
    }
```
* Đảm bảo filter chạy ngay sau `CorrelationIdGlobalFilter` (tạo `X-Request-Id`) và `RateLimitingGlobalFilter` (chống DDoS), nhưng **trước** khi request được định tuyến (Routing) sang các microservice đích.
