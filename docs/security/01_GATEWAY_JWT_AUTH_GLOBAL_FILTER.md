# Chi Tiết Mã Nguồn: `JwtAuthGlobalFilter.java`

> **Đường dẫn tệp:** [`api-gateway/src/main/java/com/bf/gateway/filter/JwtAuthGlobalFilter.java`](file:///d:/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/filter/JwtAuthGlobalFilter.java)  
> **Module:** `api-gateway`  
> **Thành phần:** Global Filter (Spring Cloud Gateway WebFlux)  
> **Vai trò:** Chốt chặn vành đai bảo mật đầu tiên (Security Perimeter). Xác thực chữ ký số RS256 của JWT Token qua JWKS của `auth-service`, tước bỏ các header giả mạo từ client (Header Sanitization) và trích xuất dữ liệu sạch gắn đè vào downstream request (Header Enrichment).

---

## 1. Khai Báo Lớp & Các Thuộc Tính

```java
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    public static final String HEADER_TENANT_ID = "X-Tenant-Id";
    public static final String HEADER_USER_ID = "X-User-Id";
    public static final String HEADER_USER_ROLE = "X-User-Role";

    private static final List<String> WHITELIST_PATHS = List.of(
            "/api/v1/auth/registration/**",
            "/api/v1/auth/tenants/resolve",
            "/api/v1/auth/staffs/login",
            "/.well-known/jwks.json",
            "/api/v1/auth/.well-known/jwks.json",
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/webjars/**"
    );

    private final ReactiveJwtDecoder jwtDecoder;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    @Value("${gateway.auth.enabled:true}")
    private boolean authEnabled;
```

### Giải thích chi tiết:
* `@Slf4j`: Cung cấp logger của SLF4J để ghi log phục vụ kiểm toán (audit) và gỡ lỗi (debug).
* `@Component`: Khai báo Bean Spring để Spring Cloud Gateway tự động quét và đưa vào chuỗi Global Filter.
* `@RequiredArgsConstructor`: Tạo constructor tiêm phụ thuộc `jwtDecoder`.
* `implements GlobalFilter, Ordered`:
  * `GlobalFilter`: Interface đánh dấu filter này sẽ chạy qua **mọi request** đi qua Gateway.
  * `Ordered`: Interface định nghĩa mức độ ưu tiên thực thi trong chuỗi filter.
* `HEADER_TENANT_ID`, `HEADER_USER_ID`, `HEADER_USER_ROLE`: Ba hằng số tên header nội bộ được sử dụng để chuyển tiếp thông tin định danh xuống các service bên dưới.
* `WHITELIST_PATHS`: Danh sách các mẫu đường dẫn công khai (Public Routes) không yêu cầu Bearer Token:
  * Đăng ký tài khoản chủ quán và tạo gian hàng (`/api/v1/auth/registration/**`).
  * Kiểm tra mã định danh gian hàng trên máy POS/KDS (`/api/v1/auth/tenants/resolve`).
  * Đăng nhập nhân viên bằng mã PIN 4 số (`/api/v1/auth/staffs/login`).
  * Công khai khóa công khai RSA JWKS (`/.well-known/jwks.json`).
  * Tài liệu OpenAPI/Swagger UI.
* `ReactiveJwtDecoder jwtDecoder`: Đối tượng phi đồng bộ (Non-blocking Reactive) dùng để giải mã và xác thực chữ ký JWT RS256.
* `ObjectMapper objectMapper`: Đối tượng chuyển đổi JSON sang byte stream để trả về thông báo lỗi 401 Unauthorized.
* `AntPathMatcher pathMatcher`: Bộ khớp đường dẫn URL hỗ trợ wildcard (`/**`).
* `@Value("${gateway.auth.enabled:true}") private boolean authEnabled;`: Cờ cho phép bật/tắt xác thực Gateway thông qua cấu hình môi trường (rất hữu ích khi chạy mock test).

---

## 2. Hàm `filter(ServerWebExchange exchange, GatewayFilterChain chain)`

> **Mục đích:** Xử lý logic lọc từng request HTTP dạng Reactive (`Mono<Void>`). Đây là hàm trọng yếu nhất của Gateway.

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
            // Header Sanitization: Loại bỏ các header người dùng giả mạo từ client
            ServerHttpRequest sanitizedRequest = request.mutate()
                    .headers(h -> {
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
                    String tenantId = jwt.getClaimAsString("tenant_id");
                    if (tenantId == null || tenantId.isBlank()) {
                        log.warn("[AUTH GATEWAY] Token missing required 'tenant_id' claim. Subject: {}", jwt.getSubject());
                        return writeUnauthorizedResponse(exchange, "Invalid authentication token: missing 'tenant_id' claim", path);
                    }

                    String userId = jwt.getSubject();
                    String role = jwt.getClaimAsString("role");

                    // 6. Header Sanitization & Enrichment:
                    // Xóa sạch các header do client tự gửi lên và gán lại bằng dữ liệu chuẩn từ JWT
                    ServerHttpRequest mutatedRequest = request.mutate()
                            .headers(h -> {
                                h.remove(HEADER_TENANT_ID);
                                h.remove(HEADER_USER_ID);
                                h.remove(HEADER_USER_ROLE);
                            })
                            .header(HEADER_TENANT_ID, tenantId)
                            .header(HEADER_USER_ID, userId != null ? userId : "")
                            .header(HEADER_USER_ROLE, role != null ? role : "")
                            .build();

                    log.debug("[AUTH GATEWAY] Successfully authenticated user: '{}', role: '{}', tenant: '{}' for path: {}",
                            userId, role, tenantId, path);

                    return chain.filter(exchange.mutate().request(mutatedRequest).build());
                })
                .onErrorResume(e -> {
                    log.warn("[AUTH GATEWAY] Token verification failed on path {}: {}", path, e.getMessage());
                    return writeUnauthorizedResponse(exchange, "Invalid or expired token: " + e.getMessage(), path);
                });
    }
```

### Giải thích từng dòng code:
1. `ServerHttpRequest request = exchange.getRequest();`: Lấy đối tượng request từ `ServerWebExchange` của WebFlux.
2. `String path = request.getURI().getPath();`: Lấy chuỗi đường dẫn URI (ví dụ: `/api/v1/products`).
3. `if (HttpMethod.OPTIONS.equals(request.getMethod()))`: Trình duyệt gửi request `OPTIONS` (Preflight request) trước khi gọi API thật để kiểm tra CORS.
4. `return chain.filter(exchange);`: Cho request `OPTIONS` đi thẳng mà không cần kiểm tra Token để tránh lỗi chặn CORS trên trình duyệt.
5. `if (!authEnabled)`: Kiểm tra cấu hình `gateway.auth.enabled`. Nếu tắt xác thực, cho đi qua ngay.
6. `if (!path.startsWith("/api/") || isWhitelisted(path))`: Kiểm tra xem đường dẫn hiện tại có thuộc danh sách miễn trừ (Swagger, Login, Register) hay không.
7. `request.mutate().headers(h -> { h.remove(HEADER_USER_ID); h.remove(HEADER_USER_ROLE); }).build();`: **Header Sanitization trên route công khai**: Kể cả khi gọi API public như đăng ký, nếu client cố tình gửi `X-User-Id` thì Gateway vẫn xóa sạch để phòng ngừa tấn công đánh lừa downstream.
8. `return chain.filter(...);`: Chuyển tiếp request đã làm sạch xuống downstream service.
9. `String authHeader = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);`: Đọc header `Authorization`.
10. `if (authHeader == null || !authHeader.regionMatches(true, 0, "Bearer ", 0, 7))`: Kiểm tra nếu thiếu header hoặc không bắt đầu bằng `"Bearer "` (so sánh không phân biệt hoa thường với `regionMatches`).
11. `return writeUnauthorizedResponse(...);`: Chặn đứng request, trả về mã lỗi HTTP 401 Unauthorized ngay tại Gateway, không cho request chạm vào mạng nội bộ.
12. `String token = authHeader.substring(7).trim();`: Cắt chuỗi lấy token JWT.
13. `if (token.isEmpty())`: Kiểm tra token rỗng sau tiền tố `Bearer `.
14. `return jwtDecoder.decode(token)`: Gọi bộ giải mã Reactive. Quá trình này sẽ:
    * Tải Public Key từ endpoint JWKS của `auth-service` (nếu chưa cache).
    * Xác thực toán học chữ ký RS256 của token.
    * Kiểm tra ngày hết hạn (`exp`) và tính hợp lệ của Header/Payload.
15. `.flatMap(jwt -> { ... })`: Xử lý kết quả khi JWT được giải mã thành công.
16. `String tenantId = jwt.getClaimAsString("tenant_id");`: Đọc claim `tenant_id` từ Token.
17. `if (tenantId == null || tenantId.isBlank())`: **Bảo vệ Multi-tenancy**: Nếu token không chứa `tenant_id`, đây là token không hợp lệ đối với hệ thống đa gian hàng. Chặn lại và trả về 401.
18. `String userId = jwt.getSubject();`: Đọc claim `sub` (User ID).
19. `String role = jwt.getClaimAsString("role");`: Đọc claim `role` (ví dụ: `OWNER`, `CASHIER`).
20. `request.mutate().headers(h -> { h.remove(HEADER_TENANT_ID); h.remove(HEADER_USER_ID); h.remove(HEADER_USER_ROLE); })`: **Xóa bỏ triệt để header giả mạo**: Bất kể client có gửi header gì lên, Gateway xóa sạch.
21. `.header(HEADER_TENANT_ID, tenantId).header(HEADER_USER_ID, userId).header(HEADER_USER_ROLE, role)`: **Ghi đè bằng dữ liệu sạch**: Gắn `tenant_id`, `user_id`, `role` lấy từ chính JWT vừa giải mã.
22. `return chain.filter(exchange.mutate().request(mutatedRequest).build());`: Chuyển tiếp request an toàn tới microservice tương ứng (`catalog-service`, `order-service`...).
23. `.onErrorResume(e -> { ... })`: Nếu giải mã thất bại (token giả, sai chữ ký, hết hạn, tamper payload), bắt lỗi và trả về HTTP 401 kèm thông báo chi tiết.

---

## 3. Hàm `isWhitelisted(String path)` (Lines 138 – 145)

> **Mục đích:** So khớp đường dẫn hiện tại với danh sách `WHITELIST_PATHS` sử dụng cơ chế wildcard của Spring.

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

### Giải thích:
* Duyệt qua từng mẫu đường dẫn trong `WHITELIST_PATHS`.
* `pathMatcher.match(pattern, path)`: Sử dụng `AntPathMatcher` để so khớp:
  * Ví dụ: Mẫu `/api/v1/auth/registration/**` sẽ khớp với `/api/v1/auth/registration/account` và `/api/v1/auth/registration/store`.
* Trả về `true` nếu khớp bất kỳ mẫu nào, ngược lại trả về `false`.

---

## 4. Hàm `writeUnauthorizedResponse(ServerWebExchange exchange, String message, String path)` (Lines 147 – 168)

> **Mục đích:** Đóng gói thông báo lỗi thành JSON envelope và ghi trực tiếp vào phản hồi HTTP của WebFlux khi request bị từ chối xác thực.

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

### Giải thích từng dòng code:
1. `ServerHttpResponse response = exchange.getResponse();`: Lấy đối tượng phản hồi HTTP của WebFlux.
2. `response.setStatusCode(HttpStatus.UNAUTHORIZED);`: Thiết lập mã trạng thái HTTP là **401 Unauthorized**.
3. `response.getHeaders().setContentType(MediaType.APPLICATION_JSON);`: Đặt header `Content-Type: application/json`.
4. `ErrorResponse errorResponse = ErrorResponse.of(...);`: Khởi tạo DTO phản hồi lỗi chuẩn tắc với mã `401`, tên lỗi, thông điệp cụ thể và đường dẫn URL bị chặn.
5. `bytes = objectMapper.writeValueAsBytes(errorResponse);`: Tuần tự hóa đối tượng `ErrorResponse` thành mảng byte UTF-8.
6. `catch (JsonProcessingException e)`: Dự phòng trường hợp lỗi serialize JSON thì dùng chuỗi JSON thô hardcode.
7. `DataBuffer buffer = response.bufferFactory().wrap(bytes);`: Đóng gói mảng byte vào `DataBuffer` của Netty/WebFlux.
8. `return response.writeWith(Mono.just(buffer));`: Ghi buffer ra network stream và trả về `Mono<Void>` hoàn tất luồng phản hồi.

---

## 5. Hàm `getOrder()` (Lines 170 – 173)

```java
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 2;
    }
```

### Giải thích:
* Xác định thứ tự chạy của filter này trong chuỗi Global Filter của Spring Cloud Gateway.
* `Ordered.HIGHEST_PRECEDENCE + 2`: Đảm bảo filter chạy **rất sớm**, ngay sau `CorrelationIdGlobalFilter` (tạo `X-Request-Id`) và `RateLimitingGlobalFilter` (chống DDoS), nhưng **trước** khi request được định tuyến (Routing) sang các microservice đích.
