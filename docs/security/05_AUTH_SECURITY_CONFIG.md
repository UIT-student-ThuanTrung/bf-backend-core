# Chi Tiết Mã Nguồn: `SecurityConfig.java` (Auth Service)

> **Đường dẫn tệp:** [`auth-service/src/main/java/com/bf/auth/config/SecurityConfig.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/config/SecurityConfig.java)  
> **Module:** `auth-service`  
> **Thành phần:** Security Configuration Class (Spring Security WebMvc)  
> **Vai trò:** Cấu hình toàn diện chính sách bảo mật cho dịch vụ nhận dạng và phân quyền. Kích hoạt Method Security (`@PreAuthorize`), băm mật khẩu/mã PIN bằng BCrypt, gắn `InternalAuthFilter` vào chuỗi filter và chuẩn hóa mã phản hồi lỗi `401 Unauthorized` / `403 Forbidden` về định dạng `ApiResponse`.

---

## 1. Khai Báo Lớp & Các Thuộc Tính (Lines 22 – 30)

```java
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(JwtProperties.class)
@RequiredArgsConstructor
public class SecurityConfig {

    private final InternalAuthFilter internalAuthFilter;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
```

### Giải thích chi tiết:
* `@Configuration`: Đánh dấu class cấu hình Spring Bean.
* `@EnableWebSecurity`: Kích hoạt bộ lọc Spring Security cho Web MVC.
* `@EnableMethodSecurity`:
  * **Trọng tâm phân quyền (RBAC):** Bật các annotation kiểm tra quyền ở cấp độ phương thức (Method-level Security) như `@PreAuthorize`, `@Secured`, `@RolesAllowed`. Nhờ đó, ta có thể đặt `@PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")` ngay trên đầu các hàm trong Controller hoặc Service.
* `@EnableConfigurationProperties(JwtProperties.class)`: Nạp cấu hình thời hạn token, issuer, key ID từ file `application.yml`.
* `@RequiredArgsConstructor`: Tạo constructor tiêm phụ thuộc `internalAuthFilter`.
* `private final ObjectMapper objectMapper`: Đối tượng chuyển đổi DTO `ApiResponse` sang chuỗi JSON khi trả về lỗi xác thực/phân quyền (được khởi tạo độc lập kèm `findAndRegisterModules()` để tránh lỗi phụ thuộc vòng lúc khởi động Spring Context).

---

## 2. Hàm `passwordEncoder()` (Lines 32 – 35)

> **Mục đích:** Cung cấp thuật toán băm (hashing) mật khẩu và mã PIN 4 số.

```java
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
```

### Giải thích chi tiết:
* `@Bean`: Đăng ký `PasswordEncoder` vào Spring Context để tiêm vào `StaffServiceImpl` và `TenantRegistrationServiceImpl`.
* `return new BCryptPasswordEncoder();`:
  * **Tại sao dùng BCrypt?**
    1. **Tự động sinh Salt:** Mỗi lần băm một mã PIN (ví dụ: `"1234"`), BCrypt tự động tạo một chuỗi salt ngẫu nhiên khác nhau. Do đó, hai nhân viên cùng đặt mã PIN `"1234"` thì chuỗi `password_hash` lưu dưới PostgreSQL vẫn hoàn toàn khác nhau, vô hiệu hóa hoàn toàn hình thức tấn công bằng bảng tính trước (Rainbow Table Attack).
    2. **Chống dò mật khẩu (Key Stretching):** BCrypt là thuật toán băm chậm có chủ đích (với cost factor mặc định là 10), khiến kẻ tấn công không thể dùng GPU để brute-force hàng triệu mã PIN mỗi giây.

---

## 3. Hàm `securityFilterChain(HttpSecurity http)` (Lines 37 – 78)

> **Mục đích:** Thiết lập tường lửa bảo vệ các endpoint HTTP, cấu hình chính sách Stateless, đăng ký xử lý lỗi chuẩn và gắn `InternalAuthFilter`.

```java
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/api/v1/auth/registration/**",
                                "/api/v1/auth/tenants/resolve",
                                "/api/v1/auth/staffs/login",
                                "/api/v1/auth/logout",
                                "/api/v1/auth/.well-known/jwks.json",
                                "/.well-known/jwks.json",
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/swagger-ui.html"
                        ).permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            ApiResponse<Void> apiResponse = ApiResponse.error(
                                    HttpStatus.UNAUTHORIZED.value(),
                                    "Unauthorized: Authentication token is missing, invalid or expired"
                            );
                            objectMapper.writeValue(response.getOutputStream(), apiResponse);
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            ApiResponse<Void> apiResponse = ApiResponse.error(
                                    HttpStatus.FORBIDDEN.value(),
                                    "Access denied: You do not have permission to perform this action"
                            );
                            objectMapper.writeValue(response.getOutputStream(), apiResponse);
                        })
                )
                .addFilterBefore(internalAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
```

### Giải thích từng dòng code:
1. `http.csrf(AbstractHttpConfigurer::disable)`: Tắt bảo vệ CSRF vì API sử dụng Bearer Token (Stateless), không dùng Cookie/Session.
2. `.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))`:
   * **Chính sách không lưu phiên (Stateless):** Spring Security sẽ không bao giờ tạo `HttpSession` trong bộ nhớ RAM của server. Mỗi request gửi lên đều phải mang theo thông tin xác thực riêng biệt, tối ưu cho kiến trúc Microservices và dễ dàng mở rộng chiều ngang (Horizontal Scaling).
3. `.authorizeHttpRequests(auth -> auth ...)`:
   * `.requestMatchers(...).permitAll()`: Danh sách các route công khai cho phép truy cập mà không cần đăng nhập:
     * Đăng ký tài khoản và tạo gian hàng (`/api/v1/auth/registration/**`).
     * Tra cứu cửa hàng trên POS (`/api/v1/auth/tenants/resolve`).
     * Đăng nhập ca trực của nhân viên (`/api/v1/auth/staffs/login`).
     * Endpoint công khai khóa JWKS (`/.well-known/jwks.json`).
     * Tài liệu Swagger.
   * `.anyRequest().authenticated()`: **Tất cả các route còn lại bắt buộc phải xác thực**. Ví dụ: `POST /api/v1/auth/staffs` (tạo nhân viên) nằm trong nhóm này, bắt buộc phải có thông tin user hợp lệ.
4. `.exceptionHandling(ex -> ex ...)`: Tùy biến xử lý lỗi bảo mật:
   * **`authenticationEntryPoint`**: Bắt lỗi khi request **chưa xác thực** (thiếu token, token sai hoặc hết hạn) cố tình truy cập vào endpoint bảo vệ:
     * Đặt HTTP Status là `401 Unauthorized`.
     * Đặt Header `Content-Type: application/json`.
     * Đóng gói lỗi vào DTO chuẩn `ApiResponse.error(401, "Unauthorized: Authentication token is missing, invalid or expired")`.
     * Dùng `objectMapper` ghi trực tiếp JSON ra luồng phản hồi (`response.getOutputStream()`).
   * **`accessDeniedHandler`**: Bắt lỗi khi request đã đăng nhập thành công nhưng **không đủ quyền hạn** (ví dụ: tài khoản `CASHIER` cố tình gọi API tạo nhân viên chỉ dành cho `OWNER`):
     * Đặt HTTP Status là `403 Forbidden`.
     * Đóng gói lỗi vào DTO chuẩn `ApiResponse.error(403, "Access denied: You do not have permission to perform this action")`.
5. `.addFilterBefore(internalAuthFilter, UsernamePasswordAuthenticationFilter.class)`:
   * **Thứ tự thực thi:** Đặt [`InternalAuthFilter`](./04_AUTH_INTERNAL_AUTH_FILTER.md) chạy **ngay trước** filter xác thực mặc định của Spring (`UsernamePasswordAuthenticationFilter`).
   * Đảm bảo `SecurityContextHolder` luôn được nạp đầy đủ thông tin định danh và quyền hạn trước khi Spring Security tiến hành thẩm tra thẩm quyền của người dùng.
6. `return http.build();`: Hoàn tất cấu hình chuỗi filter bảo vệ.
