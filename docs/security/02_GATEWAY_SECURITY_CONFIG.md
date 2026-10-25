# Chi Tiết Mã Nguồn: `SecurityConfig.java` (API Gateway)

> **Đường dẫn tệp:** [`api-gateway/src/main/java/com/bf/gateway/config/SecurityConfig.java`](file:///d:/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/config/SecurityConfig.java)  
> **Module:** `api-gateway`  
> **Thành phần:** Configuration Class (Spring Security WebFlux)  
> **Vai trò:** Cấu hình hạ tầng Spring Security Reactive cho Gateway. Tắt các cơ chế xác thực mặc định dạng form/cookie và đăng ký Bean `ReactiveJwtDecoder` kết nối tới endpoint JWKS của `auth-service` để xác thực JWT bất đối xứng RS256.

---

## 1. Khai Báo Lớp & Các Thuộc Tính

```java
package com.bf.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.web.server.SecurityWebFilterChain;

@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @Value("${gateway.auth.jwk-set-uri:http://localhost:8083/.well-known/jwks.json}")
    private String jwkSetUri;
```

### Giải thích chi tiết:
* `@Configuration`: Đánh dấu class chứa các khai báo Spring Bean.
* `@EnableWebFluxSecurity`: Kích hoạt cơ chế bảo mật trên nền tảng **Reactive Spring WebFlux** (thay vì WebMvc truyền thống dùng Servlet).
* `@Value("${gateway.auth.jwk-set-uri:...}")`: Đọc URL của JWKS endpoint từ file `application.yml` hoặc biến môi trường. Giá trị mặc định là `http://localhost:8083/.well-known/jwks.json` trỏ tới `auth-service`.

---

## 2. Hàm `springSecurityFilterChain(ServerHttpSecurity http)`

> **Mục đích:** Cấu hình chuỗi bảo vệ của Spring Security Reactive (`SecurityWebFilterChain`).

```java
    @Bean
    public SecurityWebFilterChain springSecurityFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .authorizeExchange(exchanges -> exchanges.anyExchange().permitAll())
                .build();
    }
```

### Giải thích từng dòng code:
1. `@Bean`: Đăng ký phương thức trả về Spring Bean quản lý chuỗi bảo mật của WebFlux.
2. `ServerHttpSecurity http`: Đối tượng cấu hình bảo mật dành riêng cho Reactive Server.
3. `.csrf(ServerHttpSecurity.CsrfSpec::disable)`:
   * **Vô hiệu hóa CSRF (Cross-Site Request Forgery)**.
   * *Lý do:* Hệ thống backend này là **Stateless RESTful API**, xác thực bằng Bearer JWT gửi trong HTTP Header `Authorization`. Client không sử dụng Cookie để lưu session, do đó hoàn toàn miễn nhiễm với tấn công CSRF. Tắt CSRF giúp tối ưu hiệu năng và tránh lỗi chặn request `POST`/`PUT`/`DELETE`.
4. `.formLogin(ServerHttpSecurity.FormLoginSpec::disable)`: Tắt trang đăng nhập HTML mặc định của Spring Security (vì hệ thống dùng giao diện Next.js riêng biệt).
5. `.httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)`: Tắt phương thức xác thực cơ bản HTTP Basic (`Authorization: Basic base64(...)`) để ép buộc toàn bộ hệ thống phải dùng Token RS256.
6. `.authorizeExchange(exchanges -> exchanges.anyExchange().permitAll())`:
   * **Cho phép mọi request đi qua lớp lọc mặc định của Spring Security**.
   * *Lý do kiến trúc quan trọng:* Trong Spring Cloud Gateway, việc chặn, lọc, kiểm tra Whitelist, tước bỏ header giả mạo (Sanitization) và làm giàu header (Enrichment) được ủy quyền hoàn toàn cho [`JwtAuthGlobalFilter`](./01_GATEWAY_JWT_AUTH_GLOBAL_FILTER.md). Điều này cho phép Gateway kiểm soát toàn diện luồng dữ liệu theo logic tùy biến nghiệp vụ SaaS Multi-tenancy.
7. `.build()`: Biên dịch và trả về đối tượng `SecurityWebFilterChain` hoàn chỉnh.

---

## 3. Hàm `reactiveJwtDecoder()`

> **Mục đích:** Khởi tạo bộ giải mã JWT bất đối xứng RS256 trong môi trường Reactive (`ReactiveJwtDecoder`).

```java
    @Bean
    @ConditionalOnMissingBean
    public ReactiveJwtDecoder reactiveJwtDecoder() {
        return NimbusReactiveJwtDecoder.withJwkSetUri(jwkSetUri).build();
    }
```

### Giải thích từng dòng code:
1. `@Bean`: Đăng ký `ReactiveJwtDecoder` là một Spring Bean để có thể `@Autowired` vào `JwtAuthGlobalFilter`.
2. `@ConditionalOnMissingBean`:
   * **Đặc tả linh hoạt cho Testing:** Bean này chỉ được tạo nếu trong Application Context chưa có Bean `ReactiveJwtDecoder` nào khác.
   * *Ứng dụng:* Khi viết Integration Test (ví dụ: `GatewayJwtAuthenticationIntegrationTest`), ta có thể dễ dàng mock một `ReactiveJwtDecoder` giả lập mà không bị xung đột với Bean thật này.
3. `NimbusReactiveJwtDecoder.withJwkSetUri(jwkSetUri).build()`:
   * Kết nối tới endpoint `jwkSetUri` (công khai bởi `auth-service`).
   * Sử dụng thư viện Nimbus JOSE JWT để tự động tải các Public Key (khóa công khai RSA 2048-bit).
   * Cơ chế **In-memory Key Caching**: Tự động lưu cache Public Key trong bộ nhớ RAM của Gateway, chỉ tải lại khi có sự thay đổi về Key ID (`kid`), giúp việc verify hàng chục nghìn request mỗi giây đạt tốc độ dưới 1ms.
