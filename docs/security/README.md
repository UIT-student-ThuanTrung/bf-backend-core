# Tài Liệu Kiến Trúc & Chi Tiết Mã Nguồn Bảo Mật (Security Architecture)

> **Dự án:** `bf-backend-core` (Hệ sinh thái SaaS F&B Đa Gian Hàng - Multi-Tenant)  
> **Thư mục:** `docs/security/`  
> **Mục tiêu:** Cung cấp tài liệu tra cứu kỹ thuật chi tiết nhất về từng tệp tin bảo mật trong hệ thống, bao gồm giải thích từng hàm, từng dòng code và luồng thực thi từ API Gateway tới cơ sở dữ liệu.

---

## 🏗️ 1. Mô Hình Phòng Thủ Đa Tầng (Defense in Depth)

Hệ thống bảo mật được xây dựng theo 3 lớp phòng thủ chặt chẽ:

```mermaid
flowchart TD
    Client["📱 Client (Web POS / Mobile App)"] -->|"Request + Bearer JWT"| GW["🚪 TẦNG 1: API GATEWAY\n(Perimeter Security)"]
    
    subgraph Layer1 ["Tầng 1: Vành đai bảo mật (api-gateway)"]
        GW --> F1["JwtAuthGlobalFilter\n- Header Sanitization\n- Verify chữ ký RS256\n- Gắn X-Internal-Secret & Dữ liệu sạch"]
        GW --> F2["RateLimitingGlobalFilter\n- Thuật toán Token Bucket\n- Chống DoS / Brute-force"]
        GW --> F3["SecurityConfig\n- WebFlux Security\n- ReactiveJwtDecoder via JWKS"]
    end

    F1 -->|"Forward Request\nX-Internal-Secret, X-Tenant-Id, X-User-Role"| Svc["🔑 TẦNG 2: MICROSERVICE NỘI BỘ\n(auth-service / catalog-service / order-service)"]

    subgraph Layer2 ["Tầng 2: Xác thực & Phân quyền nội bộ"]
        Svc --> F4["InternalAuthFilter (common-library)\n- Kiểm tra X-Internal-Secret chống giả mạo\n- Nạp SecurityContext hoặc tự giải mã Bearer Token"]
        Svc --> F5["SecurityConfig\n- @EnableMethodSecurity\n- @PreAuthorize('hasAnyRole(...)')\n- Chuẩn hóa lỗi 401/403"]
        Svc --> F6["RsaKeyProvider & JwtTokenService\n- Quản lý khóa RSA 2048-bit\n- Cấp phát JWT & JWKS Endpoint"]
    end

    F4 -->|"Service Execution"| Layer3Box["🗄️ TẦNG 3: CÁCH LY ĐA GIAN HÀNG\n(common-library / Data Layer)"]

    subgraph Layer3 ["Tầng 3: Cô lập dữ liệu Multi-Tenancy"]
        Layer3Box --> F7["TenantContextFilter & TenantContextHolder\n- Quản lý ThreadLocal cô lập\n- Tự dọn dẹp bộ nhớ"]
        Layer3Box --> F8["TenantFilterAspect\n- AOP tự động bật Hibernate Filter\n- Tự chèn WHERE tenant_id = ?"]
        Layer3Box --> F9["TenantEntityListener & BaseTenantEntity\n- Tự điền tenant_id khi INSERT (@PrePersist)"]
    end
```

---

## 📚 2. Danh Mục Tài Liệu Chi Tiết

Mỗi tệp dưới đây phân tích chi tiết một thành phần bảo mật mã nguồn, giải thích từng dòng code của toàn bộ các hàm:

| STT | Tên tài liệu | Tệp mã nguồn tương ứng | Mô tả nội dung |
| :---: | :--- | :--- | :--- |
| **01** | [`01_GATEWAY_JWT_AUTH_GLOBAL_FILTER.md`](./01_GATEWAY_JWT_AUTH_GLOBAL_FILTER.md) | `JwtAuthGlobalFilter.java` | Chốt chặn Gateway, tước bỏ header giả mạo, kiểm tra Redis Blacklist, giải mã JWT RS256 và làm giàu header nội bộ kèm `X-Internal-Secret`. |
| **02** | [`02_GATEWAY_SECURITY_CONFIG.md`](./02_GATEWAY_SECURITY_CONFIG.md) | `SecurityConfig.java` (Gateway) | Cấu hình Spring Security WebFlux, vô hiệu hóa CSRF và đăng ký `ReactiveJwtDecoder`. |
| **03** | [`03_GATEWAY_RATE_LIMITER.md`](./03_GATEWAY_RATE_LIMITER.md) | `RedisTokenBucketRateLimiter.java` | Thuật toán Token Bucket qua Redis Lua script kèm cơ chế tự phục hồi (In-memory fallback). |
| **04** | [`04_AUTH_INTERNAL_AUTH_FILTER.md`](./04_AUTH_INTERNAL_AUTH_FILTER.md) | `InternalAuthFilter.java` (common-library) | Filter xác thực 2 chế độ (Gateway headers kèm `X-Internal-Secret` vs Bearer Token), nạp `SecurityContext`. |
| **05** | [`05_AUTH_SECURITY_CONFIG.md`](./05_AUTH_SECURITY_CONFIG.md) | `SecurityConfig.java` (Auth) | Kích hoạt Method Security (`@PreAuthorize`), xử lý tập trung lỗi `401`/`403` theo chuẩn `ApiResponse`. |
| **06** | [`06_AUTH_RSA_KEY_PROVIDER.md`](./06_AUTH_RSA_KEY_PROVIDER.md) | `RsaKeyProvider.java` | Tải và quản lý cặp khóa RSA (PKCS8/X509), xuất bản JWK Set công khai cho Gateway. |
| **07** | [`07_AUTH_JWT_TOKEN_SERVICE.md`](./07_AUTH_JWT_TOKEN_SERVICE.md) | `JwtTokenServiceImpl.java` | Ký số JWT bất đối xứng RS256, đóng gói claims `tenant_id`, `role`, `username`, thời hạn. |
| **08** | [`08_COMMON_TENANT_CONTEXT_FILTER.md`](./08_COMMON_TENANT_CONTEXT_FILTER.md) | `TenantContextFilter.java` & `TenantContextHolder.java` | Quản lý vòng đời `ThreadLocal` của `tenantId`, cơ chế Scoped Execution và chống rò rỉ bộ nhớ. |
| **09** | [`09_COMMON_TENANT_FILTER_ASPECT.md`](./09_COMMON_TENANT_FILTER_ASPECT.md) | `TenantFilterAspect.java`, `TenantEntityListener.java`, `BaseTenantEntity.java` | AOP tự động chèn `WHERE tenant_id = ?` vào Hibernate SQL và tự động gán tenant khi `INSERT`. |
| **10** | [`10_SECURITY_FLOW_LOCAL_TESTING.md`](./10_SECURITY_FLOW_LOCAL_TESTING.md) | *Toàn bộ quy trình Local Dev* | Sơ đồ tuần tự và phân tích chi tiết luồng chạy bảo mật khi chạy độc lập service, test Postman/Swagger và Unit Test. |
| **11** | [`11_SECURITY_FLOW_PRODUCTION_E2E.md`](./11_SECURITY_FLOW_PRODUCTION_E2E.md) | *Toàn bộ quy trình Production* | Sơ đồ tuần tự End-to-End từ Client $\rightarrow$ Gateway (Sanitization/Enrichment với `X-Internal-Secret` & Redis Blacklist) $\rightarrow$ Microservice $\rightarrow$ Database. |
| **12** | [`12_INTERNAL_GATEWAY_SECRET.md`](./12_INTERNAL_GATEWAY_SECRET.md) | *Mô hình tin cậy Gateway - Microservice* | Giải thích vì sao cần `X-Internal-Secret`, phân tích lỗ hổng Header Spoofing, rủi ro bypass Gateway và so sánh các giải pháp tin cậy. |

---

## 🛠️ 3. Nhật Ký Khắc Phục Lỗ Hổng An Ninh (Security Remediation Logs)

| Lỗ hổng | Báo cáo chi tiết | Trạng thái | Mô tả nội dung xử lý |
| :---: | :--- | :---: | :--- |
| **Lỗ hổng 1** | [`REMEDIATION_GAP_1_COMMON_SECURITY.md`](../archive/security/REMEDIATION_GAP_1_COMMON_SECURITY.md) | ✅ Hoàn thành | Đưa `InternalAuthFilter` và `CommonSecurityConfig` vào `common-library`, kích hoạt RBAC cho `catalog-service`. |
| **Lỗ hổng 2** | [`REMEDIATION_GAP_2_INTERNAL_SECRET.md`](../archive/security/REMEDIATION_GAP_2_INTERNAL_SECRET.md) | ✅ Hoàn thành | Bắt buộc `X-Internal-Secret` giữa Gateway và Microservices, triệt tiêu 100% Header Spoofing / Gateway Bypass. |
| **Lỗ hổng 6** | [`REMEDIATION_GAP_3_ROLE_EXPANSION.md`](../archive/security/REMEDIATION_GAP_3_ROLE_EXPANSION.md) | ✅ Hoàn thành | Mở rộng hệ thống Role F&B POS với `ROLE_CASHIER`, `ROLE_WAITER`, `ROLE_KITCHEN`, `ROLE_MANAGER`. |
| **Lỗ hổng 3** | [`REMEDIATION_GAP_4_TOKEN_REVOCATION.md`](../archive/security/REMEDIATION_GAP_4_TOKEN_REVOCATION.md) | ✅ Hoàn thành | Triển khai API `/api/v1/auth/logout` và cơ chế thu hồi token tức thì qua Redis Blacklist (`jti`). |

---

## 🔒 4. Nguyên Tắc Bảo Mật Cốt Lõi Áp Dụng Trong Toàn Hệ Thống

1. **Zero Trust với Client bên ngoài:** Mọi header do Client tự gửi lên (`X-Tenant-Id`, `X-User-Role`, `X-Internal-Secret`) đều bị xem là mã độc giả mạo và bị Gateway xóa bỏ 100%.
2. **Ký số bất đối xứng (Asymmetric Cryptography - RS256):** Chỉ `auth-service` giữ Private Key để ký phát token. Gateway và các service khác chỉ giữ Public Key để kiểm tra chữ ký, loại bỏ nguy cơ lộ Secret Key đối xứng.
3. **Mô hình tin cậy nội bộ bằng `X-Internal-Secret`:** Microservice chỉ chấp nhận các header nội bộ `X-User-Id`, `X-User-Role` khi có kèm `X-Internal-Secret` hợp lệ từ Gateway, triệt tiêu nguy cơ gọi lén bypass Gateway trong mạng nội bộ.
4. **Phân lập Tenant tự động (Automated Multi-Tenancy):** Lập trình viên không cần phải nhớ truyền `tenantId` thủ công vào Service hay SQL query; tầng AOP và Entity Listener tự động bảo vệ dữ liệu ở mức Database.
5. **Không rò rỉ trạng thái (Stateless & Memory Leak-Free):** Mọi ThreadLocal (`TenantContextHolder`, `SecurityContextHolder`) bắt buộc phải được `clear()` trong khối `finally` của filter sau mỗi HTTP request.
