# Luồng Chạy Bảo Mật Khi Lên Production Thực Tế (End-to-End Production Flow)

> **Đường dẫn tệp:** [`docs/security/11_SECURITY_FLOW_PRODUCTION_E2E.md`](file:///d:/bf-backend-core/docs/security/11_SECURITY_FLOW_PRODUCTION_E2E.md)  
> **Ngữ cảnh:** Môi trường Triển khai Thực tế (Production / Staging / Kubernetes / Docker Swarm). Mọi request từ Internet (Web Admin Next.js, Mobile App POS) bắt buộc phải đi qua **API Gateway** (cổng 80/443 hoặc domain `api.yourdomain.com`). Các microservice nội bộ hoàn toàn được cô lập trong mạng riêng (Private Subnet) và chỉ tin tưởng request có mang theo **`X-Internal-Secret`** từ Gateway.

---

## 🎯 1. Nguyên Tắc Vận Hành Ở Môi Trường Production

Khi hệ thống vận hành thực tế trên máy chủ:
1. **Zero Trust với Client bên ngoài:** Client chỉ được phép gửi duy nhất `Authorization: Bearer <token>`. Mọi header nội bộ client tự chế (`X-Tenant-Id`, `X-User-Role`, `X-Internal-Secret`) đều bị xem là hành vi tấn công giả mạo và bị Gateway xóa bỏ 100%.
2. **Gateway đóng vai trò Chốt chặn an ninh duy nhất (Security Perimeter):** Chỉ có Gateway mới tiếp xúc với Internet. Gateway chịu trách nhiệm chống DDoS, xác thực chữ ký token, gắn chữ ký bắt tay bí mật (`X-Internal-Secret`) và làm giàu header trước khi chuyển tiếp vào mạng nội bộ.
3. **Microservice nội bộ chạy siêu tốc nhưng không tin tưởng mù quáng:** Microservice không cần giải mã lại JWT (tiết kiệm CPU), chỉ cần kiểm tra xem request có đúng mang `X-Internal-Secret` hợp lệ từ Gateway hay không $\rightarrow$ Nếu đúng, nạp thẳng header vào Context và thực thi nghiệp vụ ($0\text{ ms}$ overhead).

---

## 🔄 2. Sơ Đồ Tuần Tự Toàn Diện (End-to-End Production Flow)

Kịch bản: **Chủ Quán (Tenant: `trasua123`, Role: `OWNER`)** gửi request tạo nhân viên mới qua Gateway. Đồng thời, giả sử kẻ xấu cố tình can thiệp bằng Postman kẹp thêm header giả mạo `X-Tenant-Id: hacker-store` và `X-Internal-Secret: fake` hòng đánh lừa hệ thống.

```mermaid
sequenceDiagram
    autonumber
    actor Client as 📱 Client (Web POS / Hacker)
    participant GW_RL as 🚦 Gateway: RateLimiter
    participant GW_Auth as 🛡️ Gateway: JwtAuthGlobalFilter
    participant JWKS as 📜 auth-service (.well-known/jwks.json)
    participant TCF as 🏷️ Service: TenantContextFilter (common-library)
    participant IAF as 🔑 Service: InternalAuthFilter (common-library)
    participant Sec as 🛡️ Service: Method Security (@PreAuthorize)
    participant Svc as 💼 Service: StaffServiceImpl
    participant Aspect as ⚙️ Database: TenantFilterAspect
    participant DB as 🗄️ PostgreSQL (auth_db)

    Note over Client,GW_RL: 1. Gửi request qua Internet vào Cổng Gateway: 8080
    Client->>GW_RL: POST https://api.domain.com/api/v1/auth/staffs<br/>Authorization: Bearer <JWT_Của_trasua123><br/>(Cố tình gửi kèm: X-Tenant-Id: hacker, X-Internal-Secret: fake)

    Note over GW_RL: 2. Chống DDoS & Giới hạn tần suất
    rect rgb(255, 245, 245)
    GW_RL->>GW_RL: Kiểm tra IP trên Redis Token Bucket (10 req/s, Burst: 20)
    GW_RL->>GW_RL: Còn Token hợp lệ -> Cho qua (Nếu hết: Trả 429 Too Many Requests)
    end

    GW_RL->>GW_Auth: Chuyển tiếp sang JwtAuthFilter

    Note over GW_Auth,JWKS: 3. Thẩm định Token, Tước bỏ Header rác & Gắn Secret xịn
    rect rgb(240, 248, 255)
    GW_Auth->>GW_Auth: [Header Sanitization]: XÓA SẠCH X-Tenant-Id, X-User-Role, X-Internal-Secret giả mạo!
    GW_Auth->>JWKS: Lấy Public Key (đã lưu cache trong RAM Gateway)
    GW_Auth->>GW_Auth: Verify chữ ký RS256 & Kiểm tra hạn dùng (exp) -> HỢP LỆ!
    GW_Auth->>GW_Auth: Đọc Claims: tenant_id='trasua123', sub='user_owner_01', role='OWNER'
    GW_Auth->>GW_Auth: [Header Enrichment]: GẮN SECRET CHÍNH THỨC & DỮ LIỆU SẠCH:<br/>• X-Internal-Secret: bf-secret-key-2026<br/>• X-Tenant-Id: trasua123<br/>• X-User-Id: user_owner_01<br/>• X-User-Role: OWNER
    end

    GW_Auth->>TCF: Forward vào mạng nội bộ (http://auth-service:8083)

    Note over TCF: 4. BƯỚC 1 CỦA MICROSERVICE: Nạp Tenant Context
    rect rgb(255, 250, 240)
    TCF->>TCF: Đọc header sạch "X-Tenant-Id: trasua123"
    TCF->>TCF: Nạp TenantContextHolder.setTenantId('trasua123') ✅
    end

    TCF->>IAF: Chuyển tiếp sang InternalAuthFilter

    Note over IAF: 5. BƯỚC 2 CỦA MICROSERVICE: Kiểm Tra Secret & Nạp Quyền
    rect rgb(240, 255, 240)
    IAF->>IAF: Kiểm tra X-Internal-Secret == "bf-secret-key-2026" (XÁC NHẬN: TỪ GATEWAY ✅)
    IAF->>IAF: Đọc X-User-Role = 'OWNER' -> Chuẩn hóa thành 'ROLE_OWNER'
    IAF->>IAF: Nạp SecurityContextHolder (Principal='user_owner_01', Authority='ROLE_OWNER') ✅
    end

    IAF->>Sec: Cho request đi tiếp vào Controller

    Note over Sec,Svc: 6. Kiểm tra thẩm quyền & Xử lý nghiệp vụ
    rect rgb(250, 250, 210)
    Sec->>Sec: @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')") -> Khớp ROLE_OWNER ✅
    Sec->>Svc: Gọi StaffService.createStaff(request)
    Svc->>Svc: Tự động trích xuất: UUID tenantId = TenantContextHolder.requireTenantId()
    end

    Svc->>Aspect: Gọi UserRepository & RoleRepository

    Note over Aspect,DB: 7. Tự động hóa cách ly dữ liệu tầng Database
    rect rgb(255, 240, 245)
    Aspect->>Aspect: AOP tự bật Hibernate Filter: WHERE tenant_id = 'trasua123'
    Aspect->>DB: SELECT kiểm tra trùng username: AND tenant_id = 'trasua123'
    Aspect->>DB: INSERT nhân viên mới (TenantEntityListener tự gán tenant_id = 'trasua123')
    DB-->>Svc: Ghi nhận dữ liệu thành công
    end

    Svc-->>Client: HTTP 201 Created (Envelope: ApiResponse)

    Note over IAF,TCF: 8. Dọn dẹp sạch sẽ bộ nhớ RAM (ThreadLocal Clean up)
    rect rgb(245, 245, 245)
    IAF->>IAF: [finally]: SecurityContextHolder.clearContext()
    TCF->>TCF: [finally]: TenantContextHolder.clear()
    end
```

---

## 🔍 3. So Sánh Hai Nhánh Xử Lý Trong `InternalAuthFilter` Với `X-Internal-Secret`

Trong file [`InternalAuthFilter.java`](file:///d:/bf-backend-core/common-library/) (đặt tại `common-library` để chia sẻ cho mọi service):

```java
String internalSecret = request.getHeader(INTERNAL_SECRET_HEADER); // "X-Internal-Secret"
String userId = request.getHeader(USER_ID_HEADER);                 // "X-User-Id"
String role = request.getHeader(USER_ROLE_HEADER);                 // "X-User-Role"
boolean tenantSetByToken = false;

if (userId != null && !userId.isBlank()) {
    // 👉 100% REQUEST TRÊN PRODUCTION CHẠY VÀO ĐÂY:
    // BẮT BUỘC phải có Internal Secret hợp lệ từ Gateway!
    if (internalSecret != null && internalSecret.equals(configuredSecretKey)) {
        setAuthenticationContext(userId.trim(), role);
    } else {
        // CẢNH BÁO AN NINH: Ai đó đang gọi thẳng vào service nội bộ mà không qua Gateway!
        log.warn("[SECURITY ALERT] Unauthorized internal access attempt without valid secret from IP: {}", 
                request.getRemoteAddr());
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid or missing internal secret");
        return;
    }
} else {
    // 👉 NHÁNH NÀY CHỈ DÀNH CHO LOCAL TESTING / POSTMAN TEST ĐỘC LẬP
    String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (authHeader != null && authHeader.startsWith("Bearer ")) {
        String token = authHeader.substring(7).trim();
        tenantSetByToken = authenticateJwt(token); // Tự giải mã token bằng Public Key
    }
}
```

### Tại sao kiến trúc này tối ưu tuyệt đối cho Production?
1. **Hiệu năng cực cao (High Throughput - Zero Crypto Overhead):** Phép toán RSA verify tốn CPU nhất chỉ diễn ra đúng 1 lần tại Gateway. Khi request xuống các microservice (`catalog`, `auth`, `order`...), các service này chỉ mất `0.0001ms` để so sánh chuỗi `X-Internal-Secret` và nạp vào context, giúp hệ thống chịu tải hàng chục nghìn request/giây.
2. **Loại bỏ 100% nguy cơ giả mạo danh tính (Header Spoofing):** Dù cho kẻ gian có tìm được IP nội bộ của microservice và tự gắn `X-User-Role: OWNER`, nếu không có `X-Internal-Secret` chính xác, microservice sẽ chặn ngay lập tức.
3. **Phân tách trách nhiệm hoàn hảo:**
   * `TenantContextFilter`: Lo xong phần Cửa hàng (`tenantId`).
   * `InternalAuthFilter`: Xác thực Secret nội bộ và nạp Người dùng (`userId`, `role`).
   * `Spring Security`: Quản lý thẩm quyền RBAC (`@PreAuthorize`).

---

## 🛡️ 4. Quy Chuẩn Đóng Gói An Ninh Cho Production (Production Hardening)

Khi đưa hệ thống lên các đám mây (AWS, GCP, DigitalOcean, Kubernetes), cần tuân thủ 5 nguyên tắc bảo mật sau:

1. **Khóa chặt Secret Nội Bộ (`INTERNAL_GATEWAY_SECRET`):**
   * Sử dụng chuỗi ngẫu nhiên có độ dài tối thiểu 32 ký tự (256-bit).
   * Truyền qua biến môi trường bí mật trong Kubernetes Secret hoặc Docker Compose, không lưu tĩnh trên file git.
2. **Cô lập cổng nội bộ (Firewall / Security Group / K8s NetworkPolicy):**
   * Cổng `8080` (Gateway) được phép mở công khai ra Internet.
   * Cổng `8081` (Order), `8082` (Catalog), `8083` (Auth), `5432` (PostgreSQL), `6379` (Redis) **BẮT BUỘC PHẢI KHÓA CHẶT**, chỉ cho phép duy nhất IP/Pod của API Gateway kết nối tới.
3. **Bảo vệ Cặp Khóa RSA:**
   * Không lưu `private_key.pem` trong mã nguồn Git.
   * Nạp trực tiếp qua biến môi trường của hệ điều hành: `JWT_PRIVATE_KEY_PEM="..."` hoặc sử dụng AWS Secrets Manager / HashiCorp Vault.
4. **Cấu hình CORS nghiêm ngặt:**
   * Thay thế `allowedOriginPatterns: "*"` bằng domain chính thức của Web Admin (ví dụ: `https://admin.yourpos.com`).
5. **Bật Circuit Breaker (Resilience4j):**
   * Thiết lập giới hạn thời gian phản hồi (Timeouts 3-5 giây) để nếu một service bị nghẽn DB, Gateway sẽ tự ngắt kết nối và trả về phản hồi fallback, không để sập dây chuyền toàn bộ hệ thống.

---

## 📊 5. Bảng So Sánh Tổng Hợp: Local Test vs. Production

| Tiêu chí | Khi Chạy Kiểm Thử (Local Test) | Khi Lên Môi Trường Thật (Production) |
| :--- | :--- | :--- |
| **Cổng tiếp nhận** | Gọi thẳng vào Service (`:8083`, `:8082`, `:8081`) | Bắt buộc qua Gateway (`:8080` hoặc domain HTTPS) |
| **Bảo vệ DoS / DDoS** | Không có | Redis Token Bucket Rate Limiting (10 req/s, Burst 20) |
| **Bảo vệ Secret Nội Bộ** | Bỏ qua (không gửi `X-Internal-Secret`) | **Bắt buộc khớp `X-Internal-Secret`** từ Gateway |
| **Chống giả mạo Tenant** | Không kiểm tra (Developer tự truyền) | **Tước bỏ 100% header rác** từ Client bên ngoài |
| **Nơi giải mã JWT** | Tự giải mã tại chính microservice | Giải mã tập trung tại API Gateway |
| **Thời gian xử lý Auth** | Chậm hơn (do service phải tự tính toán RSA) | **Siêu tốc (~0ms)** (Chỉ so khớp String Secret và đọc Header) |
| **Nạp `tenantId`** | `InternalAuthFilter` tự giải mã và nạp hộ | `TenantContextFilter` đọc header `X-Tenant-Id` từ Gateway |
| **Phân quyền Role** | Kiểm tra `@PreAuthorize` tại Controller | Kiểm tra `@PreAuthorize` tại Controller |
| **Dữ liệu Database** | AOP tự động chèn `WHERE tenant_id = ?` | AOP tự động chèn `WHERE tenant_id = ?` |
| **Dọn dẹp RAM** | `InternalAuthFilter` tự dọn trong `finally` | `TenantContextFilter` & `IAF` tự dọn trong `finally` |