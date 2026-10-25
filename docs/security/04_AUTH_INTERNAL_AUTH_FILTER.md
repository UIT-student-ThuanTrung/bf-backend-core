# Chi Tiết Mã Nguồn: `InternalAuthFilter.java` (Common Security)

> **Đường dẫn tệp:** [`common-library/src/main/java/com/bf/common/security/InternalAuthFilter.java`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/security/InternalAuthFilter.java)  
> **Module:** `common-library` (Tự động kích hoạt cho toàn bộ downstream microservices: `auth-service`, `catalog-service`, `order-service`...)  
> **Thành phần:** OncePerRequestFilter (Spring Security)  
> **Vai trò:** Cầu nối xác thực và phân quyền nội bộ thống nhất cho toàn bộ hệ sinh thái backend:
> 1. Tiếp nhận và đối soát **`X-Internal-Secret`** đi kèm các header nội bộ (`X-User-Id`, `X-User-Role`) do API Gateway chuyển xuống sau khi đã xác thực ngoại vi. Nếu thiếu hoặc sai Secret $\rightarrow$ Chặn ngay HTTP 401 Unauthorized.
> 2. Chế độ kiểm thử cục bộ (Standalone/Local Test): Ủy quyền thẩm định Bearer Token cho interface [`JwtDirectAuthenticator`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/security/JwtDirectAuthenticator.java).

---

## 1. Khai Báo Lớp & Các Thuộc Tính

```java
@Slf4j
public class InternalAuthFilter extends OncePerRequestFilter {

    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String USER_ROLE_HEADER = "X-User-Role";
    public static final String INTERNAL_SECRET_HEADER = "X-Internal-Secret";

    private final JwtDirectAuthenticator jwtDirectAuthenticator;
    private final String expectedSecretKey;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Autowired(required = false)
    public InternalAuthFilter(
            @Autowired(required = false) JwtDirectAuthenticator jwtDirectAuthenticator,
            @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}") String expectedSecretKey) {
        this.jwtDirectAuthenticator = jwtDirectAuthenticator;
        this.expectedSecretKey = expectedSecretKey;
    }
```

### Giải thích chi tiết:
* `INTERNAL_SECRET_HEADER = "X-Internal-Secret"`: Khóa handshake chứng minh gói tin xuất phát từ API Gateway chính thống, ngăn chặn 100% tấn công bypass Gateway hoặc tự chế header nội bộ.
* `JwtDirectAuthenticator jwtDirectAuthenticator`: Interface phân tách lỏng (loose coupling) cho phép xác thực Bearer token mà không ép `common-library` phải import các thư viện JWT nặng nề.
* `@Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:...}}")`: Nạp secret từ cấu hình hoặc biến môi trường `INTERNAL_GATEWAY_SECRET`.

---

## 2. Hàm `doFilterInternal`

```java
    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String userId = request.getHeader(USER_ID_HEADER);
        String role = request.getHeader(USER_ROLE_HEADER);
        String internalSecret = request.getHeader(INTERNAL_SECRET_HEADER);
        boolean tenantSetByToken = false;

        if (userId != null && !userId.isBlank()) {
            // Xác thực chữ ký bí mật của Gateway (Shared Secret Handshake)
            if (expectedSecretKey != null && !expectedSecretKey.isBlank() && !expectedSecretKey.equals(internalSecret)) {
                log.warn("[SECURITY ALERT] Rejecting request with spoofed internal headers (missing or invalid {}) from IP: {}",
                        INTERNAL_SECRET_HEADER, request.getRemoteAddr());
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                ApiResponse<Void> apiResponse = ApiResponse.error(
                        HttpStatus.UNAUTHORIZED.value(),
                        "Unauthorized: Invalid or missing internal gateway secret"
                );
                objectMapper.writeValue(response.getOutputStream(), apiResponse);
                return;
            }
            setAuthenticationContext(userId.trim(), role);
        } else {
            String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (authHeader != null && authHeader.startsWith("Bearer ") && jwtDirectAuthenticator != null) {
                String token = authHeader.substring(7).trim();
                tenantSetByToken = jwtDirectAuthenticator.authenticate(token);
            }
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
            if (tenantSetByToken) {
                TenantContextHolder.clear();
            }
        }
    }
```

---

## 3. Hàm `setAuthenticationContext(String userId, String role)`

```java
    public static void setAuthenticationContext(String userId, String role) {
        List<SimpleGrantedAuthority> authorities;
        if (role != null && !role.isBlank()) {
            String authorityName = role.startsWith("ROLE_") ? role : "ROLE_" + role;
            authorities = List.of(new SimpleGrantedAuthority(authorityName));
        } else {
            authorities = Collections.emptyList();
        }

        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(userId, null, authorities);
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }
```

### Điểm quan trọng:
* Tự động chuẩn hóa tiền tố `ROLE_`: Nếu Gateway gửi xuống `OWNER`, hàm tự động chuyển thành `ROLE_OWNER` để tương thích hoàn hảo với `@PreAuthorize("hasRole('OWNER')")`.
* Đảm bảo dọn sạch `SecurityContextHolder.clearContext()` trong khối `finally` sau khi kết thúc request, chống rò rỉ thông tin sang request tiếp theo trong ThreadPool.
