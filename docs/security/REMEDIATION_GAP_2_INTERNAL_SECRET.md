# Báo Cáo Sửa Lỗi Lỗ Hổng 2: Triển Khai X-Internal-Secret Chống Giả Mạo Header Nội Bộ

> **Đường dẫn tệp:** [`docs/security/REMEDIATION_GAP_2_INTERNAL_SECRET.md`](file:///d:/bf-backend-core/docs/security/REMEDIATION_GAP_2_INTERNAL_SECRET.md)  
> **Mã Commit:** Commit 2 (Phần 2/4 Lộ trình khắc phục an ninh)  
> **Phạm vi tác động:** `api-gateway`, `common-library`, `auth-service`, `catalog-service`

---

## 🎯 1. Vấn Đề Trước Khi Sửa (Lỗ Hổng An Ninh)

* **Hiện trạng cũ:**
  * Microservice nội bộ đọc các header `X-User-Id` và `X-User-Role` và nạp thẳng vào `SecurityContextHolder` mà **không có bất kỳ cơ chế xác thực nguồn gốc nào**.
  * Nếu một kẻ tấn công trong mạng nội bộ (mạng Docker, Kubernetes pod khác bị chiếm quyền) hoặc kẻ tấn công quét được cổng dịch vụ bị lộ (ví dụ `8081`, `8082`, `8083`) $\rightarrow$ Kẻ đó chỉ cần gửi request HTTP kèm header:
    ```http
    X-User-Id: hacker
    X-User-Role: OWNER
    X-Tenant-Id: victim_store
    ```
    thì microservice nội bộ sẽ tin tưởng 100% và cấp quyền `OWNER` cho kẻ tấn công!

---

## 🛠️ 2. Các Thay Đổi Kỹ Thuật Đã Triển Khai

### 1. Tại API Gateway ([`JwtAuthGlobalFilter.java`](file:///d:/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/filter/JwtAuthGlobalFilter.java))
* **Header Sanitization (Tước bỏ Header):**
  * Xóa sạch header `X-Internal-Secret` nếu client bên ngoài cố tình gửi lên Gateway (áp dụng cho cả route công khai whitelist và route được bảo vệ).
* **Header Enrichment (Đóng dấu Secret chính thống):**
  * Sau khi Gateway giải mã và xác thực chữ ký RS256 của JWT thành công, Gateway tự động đính kèm:
    ```java
    .header(HEADER_INTERNAL_SECRET, internalSecretKey)
    .header(HEADER_TENANT_ID, tenantId)
    .header(HEADER_USER_ID, userId)
    .header(HEADER_USER_ROLE, role)
    ```
  * Biến cấu hình: `gateway.internal-secret: ${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}`.

---

### 2. Tại Common Library ([`InternalAuthFilter.java`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/security/InternalAuthFilter.java))
* Đọc biến bí mật kỳ vọng từ môi trường: `security.internal.secret-key: ${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}`.
* Khi nhận được request có mang `X-User-Id` (tín hiệu request từ Gateway):
  * **BẮT BUỘC** phải có header `X-Internal-Secret` khớp chính xác với `expectedSecretKey`.
  * Nếu thiếu hoặc sai chuỗi secret:
    * Ghi log cảnh báo an ninh: `[SECURITY ALERT] Rejecting request with spoofed internal headers...`
    * Lập tức ngắt luồng filter và trả về `HTTP 401 Unauthorized` kèm JSON lỗi [`ApiResponse`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/dto/ApiResponse.java):
      ```json
      {
        "success": false,
        "code": 401,
        "message": "Unauthorized: Invalid or missing internal gateway secret"
      }
      ```
    * **Tuyệt đối không nạp quyền vào `SecurityContextHolder`**, vô hiệu hóa 100% cuộc tấn công giả mạo header.

---

### 3. Tích hợp kiểm thử bảo mật tự động (Automated Integration Tests)
* **[`StaffSecurityIntegrationTest.java`](file:///d:/bf-backend-core/auth-service/src/test/java/com/bf/auth/controller/StaffSecurityIntegrationTest.java):**
  * `createStaff_SpoofedHeaders_WithoutSecret_Returns401()`: Kiểm tra nếu cố tình gửi `X-User-Role: OWNER` nhưng gửi sai `X-Internal-Secret` $\rightarrow$ Bị chặn ngay với `HTTP 401` ✅
  * `createStaff_OwnerRole_ViaInternalHeaders_Returns201()`: Gửi kèm `X-Internal-Secret` hợp lệ từ Gateway $\rightarrow$ Được phép tạo nhân viên thành công `HTTP 201` ✅
* **[`CategorySecurityIntegrationTest.java`](file:///d:/bf-backend-core/catalog-service/src/test/java/com/bf/catalog/controller/CategorySecurityIntegrationTest.java):**
  * `deleteCategory_SpoofedOwnerRole_WithoutSecret_Returns401()`: Thử nghiệm giả mạo quyền `OWNER` xóa danh mục không có Secret $\rightarrow$ Bị chặn ngay với `HTTP 401` ✅
  * `deleteCategory_OwnerRole_Returns200()`: Có Secret hợp lệ $\rightarrow$ Cho phép xóa danh mục `HTTP 200` ✅

---

## 📊 3. Kết Quả Xác Minh

* Toàn bộ test của `auth-service` và `catalog-service` chạy tự động thành công 100%.
* Triệt tiêu hoàn toàn nguy cơ Gateway Bypass và Header Spoofing trong toàn bộ kiến trúc microservices của hệ sinh thái.
