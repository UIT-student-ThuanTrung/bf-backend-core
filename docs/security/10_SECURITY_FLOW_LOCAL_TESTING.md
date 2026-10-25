# Luồng Chạy Bảo Mật Khi Kiểm Thử & Lập Trình Cục Bộ (Local & Standalone Testing Flow)

> **Đường dẫn tệp:** [`docs/security/10_SECURITY_FLOW_LOCAL_TESTING.md`](file:///d:/bf-backend-core/docs/security/10_SECURITY_FLOW_LOCAL_TESTING.md)  
> **Ngữ cảnh:** Lập trình viên chạy độc lập một microservice (ví dụ: chỉ chạy `auth-service:8083` hoặc `catalog-service:8081`), test API bằng Postman/Swagger trực tiếp vào service hoặc chạy các bài kiểm thử tự động (Unit / Integration Tests) mà **không cần bật API Gateway**.

---

## 🎯 1. Mục Đích & Bối Cảnh Sử Dụng

Khi lập trình viên phát triển tính năng hoặc kiểm thử mã nguồn trên máy cá nhân:
* **Vấn đề:** Nếu bắt buộc phải bật toàn bộ hệ sinh thái (`api-gateway`, Redis, RabbitMQ, PostgreSQL, `catalog-service`...) thì máy tính sẽ rất tốn RAM, nặng nề và khó gỡ lỗi (debug).
* **Giải pháp:** Hệ thống hỗ trợ **Chế độ kiểm thử độc lập (Direct Standalone Mode)**. Lập trình viên có thể dùng Postman gửi request có kèm `Authorization: Bearer <token>` **trực tiếp vào cổng của microservice** (ví dụ: `http://localhost:8083/api/v1/auth/staffs`), microservice sẽ tự đứng ra giải mã và phân quyền an toàn.
* **Nguyên tắc an ninh với `X-Internal-Secret`:** Ở chế độ này, lập trình viên **không có `X-Internal-Secret`**, do đó **không được phép tự gửi header `X-User-Role` hay `X-User-Id`**. Microservice chỉ chấp nhận danh tính thông qua việc giải mã chữ ký RS256 của Bearer Token (hoặc kiểm thử Integration test có nạp secret). Mọi hành vi tự chế `X-User-Role` mà không có `X-Internal-Secret` hợp lệ đều bị từ chối 100%.

---

## 🔄 2. Sơ Đồ Tuần Tự (Sequence Diagram - Local Testing)

Kịch bản: Developer dùng Postman gửi request tạo nhân viên mới trực tiếp tới `auth-service` (cổng 8083), mang theo Bearer Token của Chủ Quán (`OWNER` của quán `trasua123`).

```mermaid
sequenceDiagram
    autonumber
    actor Dev as 👨‍💻 Developer (Postman / Unit Test)
    participant TCF as 🏷️ TenantContextFilter (common-library)
    participant IAF as 🔑 InternalAuthFilter (common-library)
    participant AuthImpl as 🗝️ JwtDirectAuthenticator (RsaJwtDirectAuthenticator)
    participant Sec as 🛡️ Spring Security (@PreAuthorize)
    participant Ctrl as 🎮 StaffController & Service
    participant Aspect as ⚙️ TenantFilterAspect
    participant DB as 🗄️ Database (H2 / PostgreSQL)

    Note over Dev,TCF: 1. Gọi trực tiếp microservice (KHÔNG qua Gateway)
    Dev->>TCF: POST http://localhost:8083/api/v1/auth/staffs<br/>Authorization: Bearer <Token_RSA_OWNER><br/>(Không có X-Internal-Secret, không có X-Tenant-Id, không có X-User-Role)

    Note over TCF: 2. TenantContextFilter chạy trước
    rect rgb(255, 250, 240)
    TCF->>TCF: request.getHeader("X-Tenant-Id") -> NULL
    TCF->>TCF: Không làm gì cả, cho request đi tiếp
    end

    TCF->>IAF: Chuyển tiếp sang InternalAuthFilter

    Note over IAF,AuthImpl: 3. Chế độ Fallback qua JwtDirectAuthenticator
    rect rgb(240, 248, 255)
    IAF->>IAF: request.getHeader("X-User-Id") -> NULL<br/>(Nhận diện: Request không đi qua Gateway!)
    IAF->>IAF: Nhảy vào nhánh ELSE: Đọc header "Authorization: Bearer ..."
    IAF->>AuthImpl: jwtDirectAuthenticator.authenticate(token)
    AuthImpl->>AuthImpl: Verify chữ ký số RS256 & Kiểm tra ngày hết hạn (exp)
    AuthImpl->>AuthImpl: Trích xuất claims: sub='user_owner_01', role='OWNER', tenant_id='trasua123'
    AuthImpl->>AuthImpl: TỰ ĐỘNG NẠP HỘ: TenantContextHolder.setTenantId('trasua123')
    AuthImpl->>AuthImpl: Nạp SecurityContextHolder: Principal='user_owner_01', Authority='ROLE_OWNER'
    end

    IAF->>Sec: Cho request đi tiếp

    Note over Sec,Ctrl: 4. Kiểm tra thẩm quyền Method Security
    rect rgb(240, 255, 240)
    Sec->>Sec: Kiểm tra @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")<br/>-> Khớp ROLE_OWNER (HỢP LỆ ✅)
    Sec->>Ctrl: Gọi hàm StaffController.createStaff()
    end

    Note over Ctrl,DB: 5. Thực thi nghiệp vụ & Cách ly dữ liệu
    rect rgb(255, 245, 245)
    Ctrl->>Aspect: Gọi StaffService.createStaff()
    Aspect->>Aspect: Kích hoạt Hibernate Filter: tenantFilter (tenantId = 'trasua123')
    Aspect->>DB: Kiểm tra trùng tên nhân viên trong quán 'trasua123'
    Aspect->>DB: INSERT nhân viên mới (TenantEntityListener tự gán tenantId = 'trasua123')
    DB-->>Ctrl: Bản ghi đã lưu thành công
    end

    Ctrl-->>Dev: HTTP 201 Created (ApiResponse: Staff account created successfully)

    Note over IAF,TCF: 6. Khối finally: Dọn dẹp bộ nhớ ThreadLocal
    rect rgb(250, 240, 255)
    IAF->>IAF: SecurityContextHolder.clearContext()
    IAF->>IAF: Kiểm tra tenantSetByToken == true -> TenantContextHolder.clear() (Tự dọn dẹp!)
    TCF->>TCF: TenantContextHolder.clear()
    end
```

---

## 🔍 3. Chi Tiết Kỹ Thuật Từng Điểm Chạm (Touchpoints)

### Điểm chạm 1: `TenantContextFilter` bỏ qua an toàn
* Trong file [`TenantContextFilter.java`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/multitenancy/TenantContextFilter.java#L33-L35):
  ```java
  String headerValue = request.getHeader("X-Tenant-Id");
  if (headerValue != null && !headerValue.isBlank()) { ... }
  ```
* Vì gọi trực tiếp nên `headerValue` bằng `null`. Filter này không báo lỗi mà để request đi tiếp sang filter phía sau.

### Điểm chạm 2: `InternalAuthFilter` xử lý an toàn với `X-Internal-Secret`
* Logic rẽ nhánh trong [`InternalAuthFilter.java`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/security/InternalAuthFilter.java):
  ```java
  String internalSecret = request.getHeader(INTERNAL_SECRET_HEADER);
  String userId = request.getHeader(USER_ID_HEADER);
  String role = request.getHeader(USER_ROLE_HEADER);

  if (userId != null && !userId.isBlank()) {
      // Bắt buộc phải có X-Internal-Secret hợp lệ
      if (expectedSecretKey != null && !expectedSecretKey.isBlank() && !expectedSecretKey.equals(internalSecret)) {
          sendUnauthorizedError(response, "Invalid or missing internal gateway secret");
          return;
      }
      setAuthenticationContext(userId.trim(), role);
  } else {
      // Ủy quyền cho JwtDirectAuthenticator (nếu có đăng ký bean)
      String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
      if (authHeader != null && authHeader.startsWith("Bearer ") && jwtDirectAuthenticator != null) {
          String token = authHeader.substring(7).trim();
          tenantSetByToken = jwtDirectAuthenticator.authenticate(token);
      }
  }
  ```

### Điểm chạm 3: Decoupling bằng `JwtDirectAuthenticator`
* Nhờ thiết kế interface [`JwtDirectAuthenticator.java`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/security/JwtDirectAuthenticator.java), các downstream microservices (`catalog-service`, `order-service`) không cần kéo thêm thư viện mã hóa nặng nề Nimbus JOSE JWT mà vẫn dùng được `InternalAuthFilter`. Chỉ riêng `auth-service` (nơi nắm giữ cặp khóa RSA) mới triển khai `RsaJwtDirectAuthenticator`.

---

## 💡 4. Cách Lập Trình Viên Gọi Test Local

### Trường hợp A: Test trực tiếp vào `auth-service`
```bash
curl -X POST http://localhost:8083/api/v1/auth/staffs \
  -H "Authorization: Bearer <JWT_TOKEN_CUA_OWNER>" \
  -H "Content-Type: application/json" \
  -d '{"username":"cashier01","pin":"1234","fullName":"Thu Ngan 1","roleCode":"CASHIER"}'
```
* Service tự động bóc tách claim, nạp `TenantContext` và cấp quyền `ROLE_OWNER`.

### Trường hợp B: Integration Test giả lập Gateway
Trong các bài kiểm thử tự động (`CategorySecurityIntegrationTest`, `ProductSecurityIntegrationTest`):
```java
mockMvc.perform(delete("/api/v1/products/" + productId)
        .header("X-Tenant-Id", tenantId.toString())
        .header("X-User-Id", userId.toString())
        .header("X-User-Role", "OWNER")
        .header("X-Internal-Secret", "bf-internal-secret-token-2026")
        .contentType(MediaType.APPLICATION_JSON))
    .andExpect(status().isOk());
```
* MockMvc giả lập chính xác gói tin do API Gateway gửi xuống, không cần chạy server Gateway thật.
