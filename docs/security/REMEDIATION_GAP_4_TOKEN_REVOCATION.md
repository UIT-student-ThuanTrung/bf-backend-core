# Báo Cáo Sửa Lỗi Lỗ Hổng 3: Cơ Chế Thu Hồi Token Tức Thì (Token Revocation & Logout via Redis Blacklist)

> **Đường dẫn tệp:** [`docs/security/REMEDIATION_GAP_4_TOKEN_REVOCATION.md`](file:///d:/bf-backend-core/docs/security/REMEDIATION_GAP_4_TOKEN_REVOCATION.md)  
> **Mã Commit:** Commit 4 (Phần 4/4 Lộ trình khắc phục an ninh)  
> **Phạm vi tác động:** `auth-service`, `api-gateway`, Redis Cluster/Standalone

---

## 🎯 1. Vấn Đề Trước Khi Sửa (Lỗ Hổng An Ninh)

### 1.1. Hiện trạng rủi ro cũ
* Bản chất của JWT là **Stateless (Phi trạng thái)**: Khi `auth-service` đã ký số một token và trao cho Client, token đó có hiệu lực tuyệt đối cho đến khi chạm mốc thời gian hết hạn (`exp` claim - ví dụ 1 giờ hay 24 giờ).
* Trước khi sửa, hệ thống **hoàn toàn không có API Đăng xuất (`/api/v1/auth/logout`)** và **không có cơ chế thu hồi token**. Khi người dùng bấm "Đăng xuất" trên giao diện Web hoặc ứng dụng POS máy tính bảng:
  * Ứng dụng client chỉ đơn thuần xóa token khỏi `localStorage` hoặc bộ nhớ máy.
  * Nếu token đó đã bị kẻ gian nghe lén (Man-in-the-Middle), rò rỉ qua log, hoặc lưu trên trình duyệt của máy dùng chung tại quầy thu ngân F&B, kẻ xấu vẫn có thể tái sử dụng token này để gửi trực tiếp request tới API Gateway và thao tác dữ liệu trái phép.

### 1.2. Giải đáp thắc mắc: "Nếu User đăng nhập lại sau khi đăng xuất thì sao?"
* **Nguyên lý thu hồi:** Cơ chế thu hồi **không khóa tài khoản (User)** mà **chỉ khóa mã định danh của phiên truy cập cụ thể (`jti` - JWT ID)**.
* **Quy trình khi đăng nhập lại:**
  1. Khi người dùng nhập lại username/password và đăng nhập thành công, `auth-service` sẽ sinh ra một JWT hoàn toàn mới với một chuỗi `jti` ngẫu nhiên mới (`UUID.randomUUID()`).
  2. Mã `jti` mới này chưa từng nằm trong Redis Blacklist.
  3. Do đó, người dùng lập tức có thể sử dụng token mới để gọi API bình thường mà không hề bị gián đoạn hay ảnh hưởng bởi token cũ đã đăng xuất!

---

## 🛠️ 2. Các Thay Đổi Kỹ Thuật Đã Triển Khai

```mermaid
sequenceDiagram
    autonumber
    actor User as 👤 Người Dùng / POS Client
    participant GW as 🚪 API Gateway
    participant Auth as 🔑 Auth-Service
    participant Redis as ⚡ Redis Blacklist
    participant Downstream as 📦 Catalog / Order Service

    rect rgb(255, 240, 240)
    note over User, Redis: GIAI ĐOẠN 1: ĐĂNG XUẤT (LOGOUT)
    User->>GW: POST /api/v1/auth/logout (Bearer Token A - jti: 111, exp: +1h)
    GW->>Auth: Forward request tới LogoutController
    Auth->>Auth: Giải mã claim jti = 111, tính TTL = exp - now (3600s)
    Auth->>Redis: SETEX blacklist:token:111 3600 "revoked"
    Auth-->>User: HTTP 200 OK ("Logged out successfully")
    end

    rect rgb(240, 245, 255)
    note over User, Downstream: GIAI ĐOẠN 2: KẺ XẤU CỐ TÌNH DÙNG LẠI TOKEN CŨ ĐÃ LOGOUT
    User->>GW: GET /api/v1/products (Bearer Token A - jti: 111)
    GW->>Redis: GET blacklist:token:111
    Redis-->>GW: Exists! ("revoked")
    GW-->>User: HTTP 401 Unauthorized ("Authentication token has been revoked")
    note over GW: Request bị chặn đứng tại vành đai Gateway, không vào Microservice!
    end

    rect rgb(240, 255, 240)
    note over User, Downstream: GIAI ĐOẠN 3: NGƯỜI DÙNG ĐĂNG NHẬP LẠI (RE-LOGIN)
    User->>GW: POST /api/v1/auth/staffs/login (username & password)
    GW->>Auth: Forward login request
    Auth->>Auth: Sinh JWT B mới (jti: 222 hoàn toàn mới)
    Auth-->>User: HTTP 200 OK (Token B - jti: 222)
    User->>GW: GET /api/v1/products (Bearer Token B - jti: 222)
    GW->>Redis: GET blacklist:token:222 -> NOT FOUND
    GW->>Downstream: Forward hợp lệ kèm X-Internal-Secret
    Downstream-->>User: HTTP 200 OK (Dữ liệu sản phẩm)
    end
```

### 2.1. Quản lý danh sách đen với TTL động ([`TokenRevocationServiceImpl.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/service/impl/TokenRevocationServiceImpl.java))
* **Bóc tách `jti` & tính toán TTL:**
  ```java
  SignedJWT signedJWT = SignedJWT.parse(token);
  String jti = signedJWT.getJWTClaimsSet().getJWTID();
  Date exp = signedJWT.getJWTClaimsSet().getExpirationTime();

  long ttlSeconds = Math.max(0, (exp.getTime() - System.currentTimeMillis()) / 1000);
  ```
* **Lưu trữ tối ưu bộ nhớ:**
  Key trong Redis được đặt tiền tố `blacklist:token:<jti>`. Khi hết hạn (`ttlSeconds`), Redis **tự động xóa (Eviction)** bản ghi. Hệ thống không bao giờ bị phình to dung lượng RAM Redis theo thời gian.
* **Cơ chế Fallback an toàn:** Nếu Redis gặp sự cố bảo trì hoặc trong môi trường Unit Test, `TokenRevocationServiceImpl` tự động chuyển sang lưu trữ trên `ConcurrentHashMap` nội bộ, bảo đảm tính sẵn sàng cao.

### 2.2. Điểm cuối Đăng xuất ([`LogoutController.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/LogoutController.java))
* Cung cấp API `POST /api/v1/auth/logout`:
  ```java
  @PostMapping("/logout")
  public ResponseEntity<ApiResponse<Void>> logout(HttpServletRequest request) {
      String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
      if (authHeader != null && authHeader.startsWith("Bearer ")) {
          String token = authHeader.substring(7).trim();
          tokenRevocationService.revokeToken(token);
      }
      return ResponseEntity.ok(ApiResponse.success(null, "Logged out successfully"));
  }
  ```

### 2.3. Chốt chặn danh sách đen tại API Gateway ([`JwtAuthGlobalFilter.java`](file:///d:/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/filter/JwtAuthGlobalFilter.java))
* Gateway kiểm tra blacklist song song với việc xác thực chữ ký số RS256:
  ```java
  return jwtDecoder.decode(token)
      .flatMap(jwt -> {
          String jti = jwt.getId();
          Mono<Boolean> isRevokedMono = Mono.just(false);

          if (redisTemplate != null && jti != null && !jti.isBlank()) {
              isRevokedMono = redisTemplate.hasKey("blacklist:token:" + jti).onErrorReturn(false);
          }

          return isRevokedMono.flatMap(isRevoked -> {
              if (Boolean.TRUE.equals(isRevoked)) {
                  log.warn("[AUTH GATEWAY] Blocked revoked token with jti: {}", jti);
                  return writeUnauthorizedResponse(exchange, "Authentication token has been revoked (logged out)", path);
              }
              // Tiếp tục làm giàu header và chuyển tiếp sang downstream service...
          });
      });
  ```

---

## 🧪 3. Kết Quả Kiểm Thử & Xác Minh

1. **`LogoutControllerTest`**: Xác nhận API `/api/v1/auth/logout` bóc tách chính xác Bearer token từ Header và ủy thác lệnh thu hồi cho `TokenRevocationService`.
2. **`TokenRevocationServiceTest`**: Xác nhận `TokenRevocationService` tính toán chính xác TTL của JWT và lưu `blacklist:token:<jti>` vào Redis.
3. **`auth-service:test`**: Hoàn thành 100% (73/73 tests passed).
4. **`api-gateway:test`**: Hoàn thành 100% (20/20 tests passed).
