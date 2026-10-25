# Tại Sao Cần Internal Secret? Mô Hình Tin Cậy Giữa Gateway & Microservices (Internal Secret Trust Model)

> **Đường dẫn tệp:** [`docs/security/12_INTERNAL_GATEWAY_SECRET.md`](file:///d:/bf-backend-core/docs/security/12_INTERNAL_GATEWAY_SECRET.md)  
> **Ngữ cảnh:** Phân tích nguyên nhân cốt tử vì sao hệ thống bắt buộc phải có cơ chế **Xác thực nội bộ (Internal Trust)** giữa API Gateway và các Microservice downstream, giải pháp triển khai bằng **Header bí mật dùng chung (`X-Internal-Secret`)**, và cách triệt tiêu hoàn toàn rủi ro giả mạo danh tính (Header Spoofing / Gateway Bypass).

---

## 🎯 1. Đặt Vấn Đề: Lỗ Hổng Tin Tưởng Mù Quáng (Blind Trust Problem)

Trong kiến trúc bảo mật tập trung tại API Gateway (Gateway-Offloading Authentication):
1. **Client ngoài Internet** gửi `Authorization: Bearer <JWT>` đến Gateway.
2. **Gateway** giải mã token RS256, bóc tách claims và chuyển tiếp (forward) xuống microservice nội bộ kèm các header:
   ```http
   X-Tenant-Id: trasua123
   X-User-Id: user_01
   X-User-Role: OWNER
   ```
3. **Microservice nội bộ** (`catalog-service`, `order-service`, `auth-service`...) đọc các header này và nạp thẳng vào `SecurityContext` để cho phép thực thi nghiệp vụ.

### ⚠️ Nguy cơ chí mạng phát sinh:
```
                                INTERNET (Bên Ngoài)
                                         │
                                         ▼
                               +───────────────────+
                               │    API GATEWAY    │ (Chốt chặn xác thực)
                               +───────────────────+
                                         │  (Forward request kèm header)
                     ┌───────────────────┴───────────────────┐
                     ▼                                       ▼
            +─────────────────+                     +─────────────────+
            │ catalog-service │                     │  order-service  │
            +─────────────────+                     +─────────────────+
                     ▲
                     │ (Tấn công trực tiếp, bỏ qua Gateway!)
                     │
             [ 🦹 KẺ TẤN CÔNG ]
             Gửi thẳng: POST http://catalog-service:8082/api/v1/catalogs/products
             Header: X-Tenant-Id: victim_store
                     X-User-Role: OWNER
```

Nếu microservice nội bộ chỉ đơn thuần kiểm tra:
```java
// CODE NGUY HIỂM: Tin tưởng mù quáng mọi request có header!
String userId = request.getHeader("X-User-Id");
String role = request.getHeader("X-User-Role");

if (userId != null) {
    setAuthenticationContext(userId, role); // Cấp quyền OWNER ngay lập tức!
}
```
$\rightarrow$ **Thảm họa:** Bất kỳ ai gọi trực tiếp vào microservice và tự bịa ra 2 dòng text `X-User-Role: OWNER` đều được phong làm **Chủ quán** mà không cần bất kỳ mật khẩu hay token nào!

---

## 💥 2. Các Kịch Bản Bị Tấn Công Nếu KHÔNG Có Internal Secret

Nhiều người lầm tưởng: *"Microservice nằm ở mạng nội bộ (Private Subnet) thì làm sao hacker gọi vào được?"*. Thực tế có ít nhất **4 kịch bản tấn công kinh điển**:

### Kịch bản 1: Cấu hình nhầm Port / Firewall (Misconfigured Ports)
* Trong Docker Compose hoặc Kubernetes Service, lập trình viên vô tình `expose: "8082:8082"` hoặc cấu hình Security Group của Cloud mở dải IP công khai.
* Kẻ tấn công quét cổng (Port scan), phát hiện cổng `8082` mở $\rightarrow$ Gửi request trực tiếp kèm `X-User-Role: OWNER`, chiếm toàn quyền xóa database mà Gateway không hề hay biết!

### Kịch bản 2: Tấn công leo thang từ mạng nội bộ (Lateral Movement)
* Một ứng dụng phụ trợ trong cùng mạng (ví dụ: một container Redis web UI, Jenkins CI/CD, hoặc một microservice bên thứ ba bị lộ lỗ hổng Remote Code Execution).
* Kẻ tấn công chiếm được vỏ bọc của container đó, từ bên trong mạng nội bộ gửi HTTP request trực tiếp tới `order-service` với quyền `OWNER`.

### Kịch bản 3: Server-Side Request Forgery (SSRF)
* Một tính năng của hệ thống (ví dụ: tính năng Webhook, tải ảnh đại diện từ URL) bị kẻ xấu lợi dụng để ép server gửi request tới `http://localhost:8083/api/v1/auth/staffs` kèm header giả mạo.

### Kịch bản 4: Giả mạo từ môi trường Dev / Staging
* Lập trình viên nội bộ hoặc máy test trong mạng VPN nội bộ có thể gửi request giả mạo danh tính của bất kỳ khách hàng nào để xem trộm doanh thu.

---

## 🛡️ 3. Cơ Chế Hoạt Động Của `X-Internal-Secret` (Tam Giác Bảo Vệ)

Giải pháp **Internal Shared Secret** thiết lập một quy tắc ngầm: **Chỉ duy nhất API Gateway mới biết "mật mã handshake" để nói chuyện với các Microservice.**

```
[ CLIENT ]                      [ API GATEWAY ]                    [ MICROSERVICES (catalog/order) ]
    │                                  │                                          │
    │ 1. POST /api/v1/orders           │                                          │
    │    Authorization: Bearer <jwt>   │                                          │
    │    (Cố tình gửi kèm:             │                                          │
    │     X-Internal-Secret: fake)     │                                          │
    │─────────────────────────────────>│                                          │
    │                                  │ 2. BẢO VỆ CHỐT CHẶN:                     │
    │                                  │    • XÓA SẠCH X-Internal-Secret client gửi│
    │                                  │    • Giải mã JWT RS256 -> HỢP LỆ!        │
    │                                  │    • TỰ CHÈN:                            │
    │                                  │      X-Internal-Secret: bf-secret-2026   │
    │                                  │      X-User-Id: user_01                  │
    │                                  │      X-User-Role: OWNER                  │
    │                                  │                                          │
    │                                  │ 3. Forward kèm Secret & Header           │
    │                                  │─────────────────────────────────────────>│
    │                                  │                                          │ 4. THẨM ĐỊNH NỘI BỘ:
    │                                  │                                          │    So khớp: Secret == "bf-secret-2026"?
    │                                  │                                          │    • Đúng: Tin tưởng X-User-* ✅
    │                                  │                                          │    • Sai / Thiếu: TỪ CHỐI 401 ❌
```

### Tam giác bảo vệ 3 bước:
1. **Bước 1 (Sanitization ở Gateway):** Khách hàng bên ngoài **không thể tự gửi `X-Internal-Secret`**. Nếu có gửi lên, Gateway sẽ tước bỏ (remove) ngay ở lớp filter đầu tiên.
2. **Bước 2 (Enrichment ở Gateway):** Chỉ sau khi Gateway giải mã token JWT thành công, Gateway mới tự tay đóng dấu header bí mật `X-Internal-Secret: ${INTERNAL_SECRET}` vào gói tin chuyển tiếp.
3. **Bước 3 (Verification ở Microservice):** Bộ lọc [`InternalAuthFilter`](file:///d:/bf-backend-core/common-library/) tại microservice kiểm tra:
   * Nếu có `X-Internal-Secret` và **khớp chính xác**: Cho phép nạp `X-User-Id` và `X-User-Role` vào `SecurityContext`.
   * Nếu không có `X-Internal-Secret` mà lại có `X-User-Role`: **Cảnh báo tấn công giả mạo $\rightarrow$ Từ chối ngay lập tức (HTTP 401/403)!**

---

## ⚙️ 4. Thiết Kế Chi Tiết Triển Khai Trong Mã Nguồn

### 1. Cấu hình Biến môi trường (Environment Variable)
Khóa bí mật được lưu tập trung và truyền qua biến môi trường (hoặc Docker Compose / Kubernetes ConfigMap/Secret):
```yaml
# application.yml (Áp dụng cho cả api-gateway và các microservices qua common-library)
security:
  internal:
    secret-header: "X-Internal-Secret"
    secret-key: "${INTERNAL_GATEWAY_SECRET:bf-core-super-secret-internal-key-2026}"
```

### 2. Xử lý tại API Gateway ([`JwtAuthGlobalFilter.java`](file:///d:/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/filter/JwtAuthGlobalFilter.java))
```java
// 1. Tước bỏ header do client tự chế
ServerHttpRequest sanitizedRequest = request.mutate()
        .headers(h -> {
            h.remove(HEADER_INTERNAL_SECRET); // Xóa header giả mạo nếu có
            h.remove(HEADER_USER_ID);
            h.remove(HEADER_USER_ROLE);
            h.remove(HEADER_TENANT_ID);
        })
        .build();

// 2. Sau khi verify JWT hợp lệ, đóng dấu secret chính thức của hệ thống
ServerHttpRequest forwardRequest = sanitizedRequest.mutate()
        .header(HEADER_INTERNAL_SECRET, internalSecretKey)
        .header(HEADER_TENANT_ID, tenantId)
        .header(HEADER_USER_ID, userId)
        .header(HEADER_USER_ROLE, role)
        .build();
```

### 3. Xử lý tại Microservice ([`InternalAuthFilter.java`](file:///d:/bf-backend-core/common-library/))
```java
String internalSecret = request.getHeader(HEADER_INTERNAL_SECRET);
String userId = request.getHeader(HEADER_USER_ID);
String role = request.getHeader(HEADER_USER_ROLE);

if (userId != null && !userId.isBlank()) {
    // Trường hợp 1: Có header User -> BẮT BUỘC phải có Internal Secret hợp lệ
    if (internalSecret != null && internalSecret.equals(configuredSecretKey)) {
        // HỢP LỆ: Request từ Gateway chính thống
        setAuthenticationContext(userId.trim(), role);
    } else {
        // CẢNH BÁO: Giả mạo header nội bộ hoặc bypass Gateway!
        log.warn("[SECURITY ALERT] Detected unauthorized attempt to spoof internal headers without valid secret from IP: {}", 
                request.getRemoteAddr());
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid or missing internal secret");
        return;
    }
} else {
    // Trường hợp 2: Chế độ Local Test (Gọi trực tiếp mang Bearer Token)
    String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (authHeader != null && authHeader.startsWith("Bearer ")) {
        tenantSetByToken = authenticateJwt(authHeader.substring(7).trim());
    }
}
```

---

## ⚖️ 5. So Sánh Các Giải Pháp Xác Thực Nội Bộ (Internal Trust Solutions)

| Tiêu chí | 🔑 Shared Secret Header (`X-Internal-Secret`) | 📜 Mutual TLS (mTLS) | 🎟️ Internal JWT (Token Exchange) |
| :--- | :--- | :--- | :--- |
| **Độ phức tạp** | **Rất thấp (Dễ làm, dễ debug)** | Rất cao (Cần quản lý chứng chỉ CA, SAN, gia hạn cert) | Trung bình (Tốn thêm chi phí ký token lần 2) |
| **Tốc độ xử lý** | **Siêu tốc (~0.0001 ms)** (Chỉ so sánh 1 chuỗi String) | Tốn CPU (Bắt tay SSL/TLS cho từng socket) | Tốn CPU (Giải mã JWT 2 lần: ở Gateway & Microservice) |
| **Công cụ yêu cầu** | Không cần cài đặt gì thêm (Có sẵn trong Spring Boot) | Cần Service Mesh (Istio, Linkerd) hoặc K8s Ingress | Cần thư viện Nimbus / Key Manager |
| **Mức độ an toàn** | **Rất cao** (Khi kết hợp Private Docker Network) | **Tuyệt đối** (Mã hóa đường truyền cấp phần cứng) | **Rất cao** (Chống giả mạo bằng mật mã học) |
| **Phù hợp với** | **Hệ thống F&B POS / Startup / Scale vừa & lớn** | Ngân hàng, Quốc phòng, Hệ thống tài chính quy mô lớn | Hệ thống đa đám mây (Multi-Cloud / Public APIs) |

> 💡 **Kết luận kiến trúc:** Giải pháp **Shared Secret Header** là sự lựa chọn hoàn hảo nhất cho hệ thống backend hiện tại: vừa đạt độ an toàn cao, vừa giữ cho hệ thống nhẹ nhàng, tốc độ phản hồi tối đa (zero overhead).

---

## 📊 6. Bảng Tổng Kết Nguyên Tắc Vận Hành

```
+-------------------------------------------------------------------------------------------------+
|                                    BẢNG QUY TẮC BẢO MẬT NỘI BỘ                                   |
+=================================================================================================+
|  1. CLIENT GỬI X-Internal-Secret LÊN GATEWAY   ===>  Gateway xóa bỏ ngay lập tức (Sanitize).    |
|  2. GATEWAY GỬI X-Internal-Secret CHO SERVICE   ===>  Chỉ gửi sau khi đã xác thực xong JWT.      |
|  3. REQUEST CÓ X-User-Role NHƯNG THIẾU SECRET  ===>  Microservice từ chối ngay lập tức (401).   |
|  4. LOCAL TESTING (KHÔNG QUA GATEWAY)          ===>  Gửi Authorization: Bearer <jwt> hợp lệ.    |
+-------------------------------------------------------------------------------------------------+
```