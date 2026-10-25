# Báo Cáo Sửa Lỗi Lỗ Hổng 1: Đưa Security & RBAC Vào Common Library Cho Toàn Bộ Microservices

> **Đường dẫn tệp:** [`docs/security/REMEDIATION_GAP_1_COMMON_SECURITY.md`](file:///d:/bf-backend-core/docs/security/REMEDIATION_GAP_1_COMMON_SECURITY.md)  
> **Mã Commit:** Commit 1 (Phần 1/4 Lộ trình khắc phục an ninh)  
> **Phạm vi tác động:** `common-library`, `auth-service`, `catalog-service`

---

## 🎯 1. Vấn Đề Trước Khi Sửa (Lỗ Hổng An Ninh)

* **Hiện trạng cũ:**
  * File `InternalAuthFilter.java` và `SecurityConfig.java` chỉ tồn tại duy nhất trong `auth-service`.
  * Các downstream service quan trọng khác (`catalog-service`, `order-service`, `kitchen-service`...) hoàn toàn **chưa có `spring-boot-starter-security`** và chưa có bộ lọc đọc header nội bộ `X-User-Role`.
* **Hậu quả an ninh:**
  * Các controller của `catalog-service` (như [`CategoryController`](file:///d:/bf-backend-core/catalog-service/src/main/java/com/bf/catalog/controller/CategoryController.java)) không thể bật kiểm tra quyền `@PreAuthorize`.
  * Bất kỳ request nào vào được cổng mạng nội bộ của `catalog-service` đều có thể thực hiện mọi thao tác (xóa danh mục, sửa món ăn) mà không bị kiểm soát vai trò người dùng (kể cả nhân viên `STAFF` cũng xóa được dữ liệu của `OWNER`).

---

## 🛠️ 2. Các Thay Đổi Kỹ Thuật Đã Triển Khai

### 1. Trích xuất bộ lọc dùng chung vào `common-library`
* **[`com.bf.common.security.InternalAuthFilter`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/security/InternalAuthFilter.java):**
  * Tự động đọc `X-User-Id` và `X-User-Role` do Gateway chuyển tiếp $\rightarrow$ Nạp `SecurityContextHolder` với quyền hạn chuẩn `ROLE_<ROLE_NAME>`.
  * Khối `finally` luôn gọi `SecurityContextHolder.clearContext()` và `TenantContextHolder.clear()` để triệt tiêu nguy cơ rò rỉ bộ nhớ luồng ThreadLocal.
* **[`com.bf.common.security.JwtDirectAuthenticator`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/security/JwtDirectAuthenticator.java):**
  * Thiết kế Interface ủy quyền xác thực Bearer token độc lập, giúp `common-library` không bị dính phụ thuộc nặng nề vào các thư viện crypto (Nimbus JOSE) của riêng `auth-service`.
* **[`com.bf.common.security.CommonSecurityConfig`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/security/CommonSecurityConfig.java):**
  * Cấu hình `@EnableWebSecurity` và `@EnableMethodSecurity`.
  * Tự động cung cấp bean `SecurityFilterChain` mặc định cho các service downstream:
    * Vô hiệu hóa CSRF (Stateless API).
    * Cho phép công khai tài nguyên tài liệu Swagger/OpenAPI (`/v3/api-docs/**`, `/swagger-ui/**`) và `/actuator/**`.
    * Yêu cầu xác thực (`authenticated()`) cho toàn bộ các endpoint nghiệp vụ `/api/**`.
    * Chuẩn hóa mã lỗi `401 Unauthorized` và `403 Forbidden` trả về JSON theo đúng chuẩn [`ApiResponse`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/dto/ApiResponse.java).
    * Đặt điều kiện `@ConditionalOnMissingBean(SecurityFilterChain.class)` để các service đặc thù (như `auth-service`) có thể tự do mở thêm các endpoint công khai (như `/login`, `/register`).
* **[`com.bf.common.config.CommonAutoConfiguration`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/config/CommonAutoConfiguration.java):**
  * Tự động đăng ký `InternalAuthFilter` và import `CommonSecurityConfig` khi service có Spring Security.
* **[`com.bf.common.exception.BaseGlobalExceptionHandler`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/exception/BaseGlobalExceptionHandler.java):**
  * Bổ sung bộ bắt lỗi `@ExceptionHandler(AccessDeniedException.class)` $\rightarrow$ Trả về `HTTP 403 Forbidden`.
  * Bổ sung bộ bắt lỗi `@ExceptionHandler(AuthenticationException.class)` $\rightarrow$ Trả về `HTTP 401 Unauthorized`.

---

### 2. Tinh gọn và tái cấu trúc `auth-service`
* Xóa bỏ file `InternalAuthFilter.java` trùng lặp trong `auth-service/src/main/java/com/bf/auth/config/`.
* Tạo [`RsaJwtDirectAuthenticator.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/config/RsaJwtDirectAuthenticator.java) kế thừa `JwtDirectAuthenticator` để tự động verify token RS256 khi kiểm thử độc lập.
* Cập nhật [`SecurityConfig.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/config/SecurityConfig.java) và [`StaffSecurityIntegrationTest.java`](file:///d:/bf-backend-core/auth-service/src/test/java/com/bf/auth/controller/StaffSecurityIntegrationTest.java) dùng `InternalAuthFilter` từ `common-library`.

---

### 3. Kích hoạt bảo vệ RBAC cho `catalog-service`
* Bổ sung dependency `spring-boot-starter-security` và `spring-security-test` vào [`catalog-service/build.gradle`](file:///d:/bf-backend-core/catalog-service/build.gradle).
* Gắn annotation thẩm quyền RBAC trên [`CategoryController.java`](file:///d:/bf-backend-core/catalog-service/src/main/java/com/bf/catalog/controller/CategoryController.java):
  * `@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")` cho các hành động tạo mới (`POST`), chỉnh sửa (`PUT`).
  * `@PreAuthorize("hasRole('OWNER')")` cho hành động xóa danh mục (`DELETE`).
* Tạo bộ kiểm thử tích hợp an ninh: [`CategorySecurityIntegrationTest.java`](file:///d:/bf-backend-core/catalog-service/src/test/java/com/bf/catalog/controller/CategorySecurityIntegrationTest.java):
  * Test 1: Gọi API khi chưa đăng nhập $\rightarrow$ Chặn với `HTTP 401 Unauthorized` ✅
  * Test 2: Nhân viên `STAFF` cố tình xóa danh mục $\rightarrow$ Chặn với `HTTP 403 Forbidden` ✅
  * Test 3: Chủ quán `OWNER` xóa danh mục $\rightarrow$ Cho phép thực thi thành công `HTTP 200 OK` ✅

---

## 📊 3. Kết Quả Kiểm Thử

Toàn bộ 19 tác vụ kiểm thử tự động của cả 3 module (`common-library`, `catalog-service`, `auth-service`) đã hoàn thành thành công 100%:
* `auth-service:test`: **Thành công**
* `catalog-service:test`: **Thành công (25/25 tests pass)**
