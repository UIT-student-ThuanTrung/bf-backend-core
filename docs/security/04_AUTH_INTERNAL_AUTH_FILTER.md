# Chi Tiết Mã Nguồn: `InternalAuthFilter.java` (Auth Service)

> **Đường dẫn tệp:** [`auth-service/src/main/java/com/bf/auth/config/InternalAuthFilter.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/config/InternalAuthFilter.java)  
> **Module:** `auth-service`  
> **Thành phần:** OncePerRequestFilter (Spring Security)  
> **Vai trò:** Cầu nối xác thực nội bộ cho `auth-service`. Tiếp nhận và xử lý song song 2 phương thức:
> 1. Header nội bộ (`X-User-Id`, `X-User-Role`) do API Gateway chuyển xuống sau khi đã xác thực ngoại vi.
> 2. Bearer Token (`Authorization: Bearer <jwt>`) tự giải mã bằng Public Key RSA của `auth-service` khi được gọi trực tiếp hoặc khi chạy Integration Test.

---

## 1. Khai Báo Lớp & Các Thuộc Tính (Lines 36 – 45)

```java
@Slf4j
@Component
@RequiredArgsConstructor
public class InternalAuthFilter extends OncePerRequestFilter {

    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String USER_ROLE_HEADER = "X-User-Role";

    private final RsaKeyProvider rsaKeyProvider;
```

### Giải thích chi tiết:
* `@Slf4j`: Cung cấp đối tượng `log` của thư viện SLF4J để ghi log cảnh báo (warning, error) khi token không hợp lệ hoặc hết hạn.
* `@Component`: Đăng ký class này là một **Spring Bean** để Spring tự động quản lý vòng đời và tiêm (inject) vào cấu hình Security.
* `@RequiredArgsConstructor`: Annotation của Lombok tự sinh constructor cho các thuộc tính `final` (`rsaKeyProvider`).
* `extends OncePerRequestFilter`: Đảm bảo filter này chỉ chạy **đúng một lần duy nhất** cho mỗi HTTP request gửi tới server (tránh bị kích hoạt lặp lại khi có forward/include nội bộ).
* `USER_ID_HEADER = "X-User-Id"` & `USER_ROLE_HEADER = "X-User-Role"`: 2 hằng số tên header nội bộ được API Gateway gắn vào sau khi Gateway đã xác thực JWT.
* `private final RsaKeyProvider rsaKeyProvider`: Thành phần cung cấp cặp khóa RSA, cụ thể là Public Key để verify chữ ký RS256 khi người dùng gọi trực tiếp tới service mà không qua Gateway.

---

## 2. Hàm `doFilterInternal` (Lines 47 – 72)

> **Mục đích:** Là hàm callback chính đón bắt mọi HTTP Request gửi đến `auth-service`. Hàm này quyết định xem request sẽ được xác thực qua **Header nội bộ** hay qua **Bearer JWT Token**, và đảm bảo dọn dẹp bộ nhớ an toàn.

```java
    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String userId = request.getHeader(USER_ID_HEADER);
        String role = request.getHeader(USER_ROLE_HEADER);
        boolean tenantSetByToken = false;

        if (userId != null && !userId.isBlank()) {
            setAuthenticationContext(userId.trim(), role);
        } else {
            String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                String token = authHeader.substring(7).trim();
                tenantSetByToken = authenticateJwt(token);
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

### Giải thích từng dòng code:
1. `String userId = request.getHeader(USER_ID_HEADER);`: Đọc giá trị header `X-User-Id` từ request.
2. `String role = request.getHeader(USER_ROLE_HEADER);`: Đọc giá trị header `X-User-Role` từ request.
3. `boolean tenantSetByToken = false;`: Biến cờ (flag). Nếu request không có header mà phải tự parse từ Bearer JWT, cờ này sẽ đánh dấu `true` để tí nữa biết đường dọn dẹp trong khối `finally`.
4. `if (userId != null && !userId.isBlank())`: **Trường hợp 1 (Đi qua Gateway)**: Nếu có header `X-User-Id` hợp lệ.
5. `setAuthenticationContext(userId.trim(), role);`: Gọi hàm phụ trợ để tạo phiên đăng nhập (Authentication) và nạp vào Spring Security.
6. `else`: **Trường hợp 2 (Gọi trực tiếp / Chạy Test)**: Không có header `X-User-Id`.
7. `String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);`: Lấy header `Authorization` (ví dụ: `Bearer eyJhbGciOi...`).
8. `if (authHeader != null && authHeader.startsWith("Bearer "))`: Kiểm tra xem header này có tồn tại và có bắt đầu bằng tiền tố `"Bearer "` hay không.
9. `String token = authHeader.substring(7).trim();`: Cắt bỏ đúng 7 ký tự đầu (`"Bearer "`) để lấy chuỗi mã hóa JWT nguyên bản.
10. `tenantSetByToken = authenticateJwt(token);`: Gọi hàm giải mã JWT bằng khóa RSA. Nếu JWT có chứa `tenant_id` và hàm đã nạp vào ThreadLocal thì gán `tenantSetByToken = true`.
11. `try { filterChain.doFilter(request, response); }`: **Cho request đi tiếp** qua các filter tiếp theo của Spring Security và đi vào Controller để xử lý logic.
12. `finally { ... }`: **Khối dọn dẹp bắt buộc**: Luôn luôn chạy sau khi request kết thúc (kể cả khi code văng Exception).
13. `SecurityContextHolder.clearContext();`: Xóa sạch thông tin đăng nhập của Thread hiện tại. Điều này cực kỳ quan trọng vì Web Server (Tomcat) sử dụng **Thread Pool** (tái sử dụng Thread). Nếu không xóa, request của người dùng sau có nguy cơ dùng lại Thread này và bị "nhầm" quyền của người dùng trước.
14. `if (tenantSetByToken) { TenantContextHolder.clear(); }`: Nếu chính filter này đã nạp `tenant_id` vào ThreadLocal từ token, thì phải dọn sạch ngay để tránh rò rỉ dữ liệu giữa các quán.

---

## 3. Hàm `setAuthenticationContext` (Lines 74 – 86)

> **Mục đích:** Nhận `userId` và `role`, chuẩn hóa vai trò thành định dạng chuẩn của Spring Security (thêm tiền tố `ROLE_`), sau đó lưu đối tượng Authentication vào `SecurityContextHolder`.

```java
    private void setAuthenticationContext(String userId, String role) {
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

### Giải thích từng dòng code:
1. `List<SimpleGrantedAuthority> authorities;`: Khai báo danh sách chứa quyền hạn người dùng.
2. `if (role != null && !role.isBlank())`: Kiểm tra xem người dùng có được gán vai trò không.
3. `String authorityName = role.startsWith("ROLE_") ? role : "ROLE_" + role;`: **Chuẩn hóa Role**: Spring Security quy ước quyền hạn của vai trò phải bắt đầu bằng `ROLE_`. Nếu `role` là `"OWNER"`, dòng này đổi thành `"ROLE_OWNER"`. Nhờ đó annotation `@PreAuthorize("hasRole('OWNER')")` ở Controller mới nhận diện chính xác.
4. `authorities = List.of(new SimpleGrantedAuthority(authorityName));`: Đóng gói tên quyền thành một đối tượng `SimpleGrantedAuthority`.
5. `else { authorities = Collections.emptyList(); }`: Nếu không có vai trò, gán danh sách quyền rỗng (được xác thực nhưng không có quyền hạn cụ thể).
6. `UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(userId, null, authorities);`: Tạo đối tượng đại diện cho một phiên đăng nhập hợp lệ trong Spring Security:
   * **Principal (Chủ thể):** `userId`.
   * **Credentials (Chứng thực):** `null` (vì đã xác thực xong qua token, không lưu lại password/token trong RAM để bảo mật).
   * **Authorities (Danh sách quyền):** Danh sách quyền vừa tạo ở trên.
7. `SecurityContextHolder.getContext().setAuthentication(authentication);`: Lưu đối tượng `authentication` vào `SecurityContext` của luồng hiện tại. Từ lúc này, Spring Security biết rằng user này **đã đăng nhập** và mang quyền gì.

---

## 4. Hàm `authenticateJwt` (Lines 88 – 126)

> **Mục đích:** Tự giải mã token RS256, kiểm tra tính toán học của chữ ký số bằng Public Key, kiểm tra ngày hết hạn, và trích xuất các claims (`sub`, `role`, `tenant_id`).

```java
    private boolean authenticateJwt(String token) {
        try {
            SignedJWT signedJWT = SignedJWT.parse(token);
            JWSVerifier verifier = new RSASSAVerifier(rsaKeyProvider.getPublicKey());
            if (!signedJWT.verify(verifier)) {
                log.warn("Direct JWT signature verification failed");
                return false;
            }

            Date expirationTime = signedJWT.getJWTClaimsSet().getExpirationTime();
            if (expirationTime != null && expirationTime.before(new Date())) {
                log.warn("Direct JWT token is expired");
                return false;
            }

            String userId = signedJWT.getJWTClaimsSet().getSubject();
            String role = signedJWT.getJWTClaimsSet().getStringClaim("role");
            String tenantIdStr = signedJWT.getJWTClaimsSet().getStringClaim("tenant_id");

            boolean setTenant = false;
            if (tenantIdStr != null && TenantContextHolder.getTenantId() == null) {
                try {
                    TenantContextHolder.setTenantId(UUID.fromString(tenantIdStr));
                    setTenant = true;
                } catch (IllegalArgumentException e) {
                    log.warn("Invalid tenant_id format in JWT: {}", tenantIdStr);
                }
            }

            if (userId != null && !userId.isBlank()) {
                setAuthenticationContext(userId, role);
            }

            return setTenant;
        } catch (Exception e) {
            log.warn("Failed to parse or verify direct JWT: {}", e.getMessage());
            return false;
        }
    }
```

### Giải thích từng dòng code:
1. `try {`: Mở khối kiểm tra an toàn vì việc giải mã token có thể gặp lỗi nếu client gửi token rác.
2. `SignedJWT signedJWT = SignedJWT.parse(token);`: Dùng thư viện Nimbus JOSE JWT phân tách chuỗi token base64 thành 3 phần: Header, Payload (dữ liệu claims), và Signature (chữ ký số).
3. `JWSVerifier verifier = new RSASSAVerifier(rsaKeyProvider.getPublicKey());`: Tạo bộ kiểm tra chữ ký RSA với khóa công khai (**Public Key**) lấy từ `RsaKeyProvider`.
4. `if (!signedJWT.verify(verifier))`: Thực hiện phép toán kiểm tra chữ ký:
   * Nếu chữ ký không khớp (token bị sửa đổi dữ liệu hoặc ký bởi private key lạ) $\rightarrow$ Ghi log cảnh báo `log.warn(...)` và trả về `false` (từ chối xác thực).
5. `Date expirationTime = signedJWT.getJWTClaimsSet().getExpirationTime();`: Đọc claim `exp` (thời điểm hết hạn) từ token.
6. `if (expirationTime != null && expirationTime.before(new Date()))`: So sánh thời điểm hết hạn với thời gian hiện tại (`new Date()`).
   * Nếu đã quá hạn $\rightarrow$ Ghi log cảnh báo `token is expired` và trả về `false`.
7. `String userId = signedJWT.getJWTClaimsSet().getSubject();`: Trích xuất claim `sub` (Subject), chứa ID của người dùng.
8. `String role = signedJWT.getJWTClaimsSet().getStringClaim("role");`: Trích xuất claim `role` (ví dụ: `OWNER`).
9. `String tenantIdStr = signedJWT.getJWTClaimsSet().getStringClaim("tenant_id");`: Trích xuất claim `tenant_id` chứa UUID của cửa hàng.
10. `boolean setTenant = false;`: Biến cờ theo dõi việc nạp tenant.
11. `if (tenantIdStr != null && TenantContextHolder.getTenantId() == null)`: Kiểm tra nếu trong token có `tenant_id` và hiện tại trong `TenantContextHolder` chưa có (để không ghi đè nếu filter trước đó đã set).
12. `TenantContextHolder.setTenantId(UUID.fromString(tenantIdStr)); setTenant = true;`: Chuyển chuỗi UUID thành đối tượng `UUID`, nạp vào ThreadLocal của `TenantContextHolder`, và bật cờ `setTenant = true`.
13. `catch (IllegalArgumentException e)`: Nếu chuỗi `tenantIdStr` không đúng chuẩn định dạng UUID (ví dụ bị cắt bớt ký tự), log cảnh báo thay vì làm sập ứng dụng.
14. `if (userId != null && !userId.isBlank()) { setAuthenticationContext(userId, role); }`: Nếu có `userId`, gọi hàm ở Mục 3 để nạp quyền vào Spring SecurityContext.
15. `return setTenant;`: Trả về `true` (nếu đã nạp tenant) hoặc `false` để hàm `doFilterInternal` ghi nhận.
16. `catch (Exception e)`: Nếu token bị lỗi format nghiêm trọng không thể parse được, bắt toàn bộ ngoại lệ, log cảnh báo và trả về `false` an toàn.
