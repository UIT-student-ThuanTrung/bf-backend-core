# Luồng Chạy Bảo Mật Khi Kiểm Thử & Lập Trình Cục Bộ (Local & Standalone Testing Flow)

> **Đường dẫn tệp:** [`docs/security/10_SECURITY_FLOW_LOCAL_TESTING.md`](file:///d:/bf-backend-core/docs/security/10_SECURITY_FLOW_LOCAL_TESTING.md)  
> **Ngữ cảnh:** Lập trình viên chạy độc lập một microservice (ví dụ: chỉ chạy `auth-service:8083` hoặc `catalog-service:8082`), test API bằng Postman/Swagger trực tiếp vào service hoặc chạy các bài kiểm thử tự động (Unit / Integration Tests) mà **không cần bật API Gateway**.

---

## 🎯 1. Mục Đích & Bối Cảnh Sử Dụng

Khi lập trình viên phát triển tính năng hoặc kiểm thử mã nguồn trên máy cá nhân:
* **Vấn đề:** Nếu bắt buộc phải bật toàn bộ hệ sinh thái (`api-gateway`, Redis, RabbitMQ, PostgreSQL, `catalog-service`...) thì máy tính sẽ rất tốn RAM, nặng nề và khó gỡ lỗi (debug).
* **Giải pháp:** Hệ thống hỗ trợ **Chế độ kiểm thử độc lập (Direct Standalone Mode)**. Lập trình viên có thể dùng Postman gửi request có kèm `Authorization: Bearer <token>` **trực tiếp vào cổng của microservice** (ví dụ: `http://localhost:8083/api/v1/auth/staffs`), microservice sẽ tự đứng ra giải mã và phân quyền an toàn.
* **Nguyên tắc an ninh với `X-Internal-Secret`:** Ở chế độ này, lập trình viên **không có `X-Internal-Secret`**, do đó **không được phép tự gửi header `X-User-Role` hay `X-User-Id`**. Microservice chỉ chấp nhận danh tính thông qua việc giải mã chữ ký RS256 của Bearer Token. Mọi hành vi tự chế `X-User-Role` mà không có `X-Internal-Secret` hợp lệ đều bị từ chối 100%.

---

## 🔄 2. Sơ Đồ Tuần Tự (Sequence Diagram - Local Testing)

Kịch bản: Developer dùng Postman gửi request tạo nhân viên mới trực tiếp tới `auth-service` (cổng 8083), mang theo Bearer Token của Chủ Quán (`OWNER` của quán `trasua123`).

```mermaid
sequenceDiagram
    autonumber
    actor Dev as 👨‍💻 Developer (Postman / Unit Test)
    participant TCF as 🏷️ TenantContextFilter (common-library)
    participant IAF as 🔑 InternalAuthFilter (common-library)
    participant RSA as 🗝️ RsaKeyProvider / Public Key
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

    Note over IAF,RSA: 3. Chế độ Fallback tự thẩm định Token
    rect rgb(240, 248, 255)
    IAF->>IAF: request.getHeader("X-User-Id") -> NULL<br/>(Nhận diện: Request không đi qua Gateway!)
    IAF->>IAF: Nhảy vào nhánh ELSE: Đọc header "Authorization: Bearer ..."
    IAF->>RSA: Lấy Public Key từ RsaKeyProvider
    IAF->>IAF: Verify chữ ký số RS256 & Kiểm tra ngày hết hạn (exp)
    IAF->>IAF: Trích xuất claims từ JWT:<br/>• sub = 'user_owner_01'<br/>• role = 'OWNER'<br/>• tenant_id = 'trasua123'
    IAF->>IAF: TỰ ĐỘNG NẠP HỘ: TenantContextHolder.setTenantId('trasua123')<br/>(Bật cờ: tenantSetByToken = true)
    IAF->>IAF: Nạp SecurityContextHolder: Principal='user_owner_01', Authority='ROLE_OWNER'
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
* Logic rẽ nhánh trong [`InternalAuthFilter.java`](file:///d:/bf-backend-core/common-library/):
  ```java
  String internalSecret = request.getHeader("X-Internal-Secret");
  String userId = request.getHeader("X-User-Id");
  String role = request.getHeader("X-User-Role");

  if (userId != null && !userId.isBlank()) {
      // Nhánh Gateway: BẮT BUỘC phải có Secret hợp lệ
      if (internalSecret != null && internalSecret.equals(expectedSecret)) {
          setAuthenticationContext(userId.trim(), role);
      } else {
          // Kẻ gian tự gửi X-User-Id mà không có Secret hợp lệ -> BỊ CHẶN NGAY!
          response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid internal secret");
          return;
      }
  } else {
      // 👉 NHÁNH LOCAL TESTING: Không có X-User-Id, đọc trực tiếp Bearer JWT
      String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
      if (authHeader != null && authHeader.startsWith("Bearer ")) {
          String token = authHeader.substring(7).trim();
          tenantSetByToken = authenticateJwt(token); // Tự giải mã JWT bằng RSA Public Key!
      }
  }
  ```
* **Hành động "Làm hộ":** Vì `TenantContextFilter` không đọc được `X-Tenant-Id`, hàm `authenticateJwt()` tự đọc claim `tenant_id` từ Token và nạp vào `TenantContextHolder`:
  ```java
  TenantContextHolder.setTenantId(UUID.fromString(tenantIdStr));
  setTenant = true;
  ```
  Nhờ đó, tầng Service và Repository bên dưới vẫn có đầy đủ `tenantId` để truy vấn dữ liệu mà không bị văng lỗi `IllegalStateException`.

### Điểm chạm 3: Dọn dẹp độc lập trong khối `finally`
* Nhờ cờ `tenantSetByToken = true`, khối `finally` của `InternalAuthFilter` biết rằng chính nó đã nạp `tenantId` vào ThreadLocal:
  ```java
  finally {
      SecurityContextHolder.clearContext();
      if (tenantSetByToken) {
          TenantContextHolder.clear(); // Tự dọn sạch RAM luồng hiện tại
      }
  }
  ```

---

## 🧪 4. Kịch Bản Kiểm Thử Tự Động (Integration Test Minh Họa)

Cơ chế này được áp dụng trực tiếp trong bộ kiểm thử [`StaffSecurityIntegrationTest.java`](file:///d:/bf-backend-core/auth-service/src/test/java/com/bf/auth/controller/StaffSecurityIntegrationTest.java):

```java
@Test
@DisplayName("Cho phép request role OWNER khi gửi Bearer JWT token trực tiếp -> HTTP 201 Created")
void createStaff_OwnerRole_ViaBearerJwt_Returns201() throws Exception {
    // 1. Sinh Token RS256 chuẩn của OWNER
    String ownerToken = jwtTokenService.generateStaffToken(ownerUser, tenantId, null);

    // 2. Bắn trực tiếp vào MockMvc với Header Authorization (Không kẹp X-Tenant-Id hay X-User-Role)
    mockMvc.perform(post("/api/v1/auth/staffs")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(request)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.success").value(true));
}

@Test
@DisplayName("Chặn đứng nếu tự gửi X-User-Role mà không có X-Internal-Secret hợp lệ -> HTTP 401 Unauthorized")
void reject_SpoofedUserRole_WithoutInternalSecret() throws Exception {
    mockMvc.perform(post("/api/v1/auth/staffs")
                    .header("X-User-Id", "hacker_01")
                    .header("X-User-Role", "OWNER")
                    // Cố tình không gửi X-Internal-Secret
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(request)))
            .andExpect(status().isUnauthorized());
}
```

---

## 💡 5. Tổng Kết Luồng Local Testing
| Đặc điểm | Trạng thái ở Local Testing |
| :--- | :--- |
| **API Gateway** | Không cần bật (Offline) |
| **Yêu cầu `X-Internal-Secret`** | Không yêu cầu (Bỏ trống vì không đi qua Gateway) |
| **Chống giả mạo Header** | Tự chế `X-User-Role` mà thiếu Secret sẽ bị chặn ngay (HTTP 401) |
| **Nơi giải mã JWT** | Tự giải mã tại microservice bằng Public Key |
| **Nguồn nạp `tenantId`** | Trích xuất trực tiếp từ claim `tenant_id` trong JWT |
| **Nguồn nạp `role`** | Trích xuất trực tiếp từ claim `role` trong JWT |
| **Dọn dẹp bộ nhớ** | `InternalAuthFilter` tự nạp và tự xóa trong `finally` |
| **Ưu điểm** | Tiết kiệm RAM máy tính, debug nhanh, viết Unit/Integration test độc lập |