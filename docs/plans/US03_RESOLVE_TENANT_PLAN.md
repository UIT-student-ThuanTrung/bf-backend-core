# Kế hoạch Triển khai US-03: [Đăng nhập Chặng 1] Xác thực Mã gian hàng (tenant_code)

![Mô tả Subtasks US-03 trên Jira](/C:/Users/PC/.gemini/antigravity/brain/21cff5f6-5c9b-41be-a3f6-7fd8ca232e56/.user_uploaded/media_1791599307196.png)

---

## 1. Tổng quan Trạng thái Tiến độ (Progress Summary)

| Phase | Nội dung công việc | Thuộc Subtask Jira | Module | Trạng thái |
| :---: | :--- | :---: | :---: | :---: |
| **Phase 1** | Thiết kế DTOs (Records & Validation) | Task #18 | `auth-service` | ✅ **ĐÃ HOÀN THÀNH** *(Commit `2ff2c30`)* |
| **Phase 2** | MapStruct Mapper (Entity $\rightarrow$ Response) | Task #18 | `auth-service` | ✅ **ĐÃ HOÀN THÀNH** *(Commit `01b57b6`)* |
| **Phase 3** | Service Layer & Business Logic | Task #18 | `auth-service` | ✅ **ĐÃ HOÀN THÀNH** *(Commit `6aec133`)* |
| **Phase 4** | Controller Layer (`/resolve`) | Task #18 | `auth-service` | ✅ **ĐÃ HOÀN THÀNH** *(Commit `3c5bd62`)* |
| **Phase 5** | Service Layer Automated Unit Tests | Task #18 | `auth-service` | ✅ **ĐÃ HOÀN THÀNH** *(5 test cases pass 100%)* |
| **Phase 6** | Khởi tạo module `api-gateway` & Main Class | Task #19 | `api-gateway` | ✅ **ĐÃ HOÀN THÀNH** *(Commit `cc1350c`)* |
| **Phase 7** | Cấu hình Gateway Routing sang `auth-service` | Task #19 | `api-gateway` | ✅ **ĐÃ HOÀN THÀNH** |
| **Phase 8** | Cấu hình Global CORS Filter cho Next.js | Task #19 | `api-gateway` | ✅ **ĐÃ HOÀN THÀNH** |
| **Phase 9** | Thiết lập Security & Public Route Whitelist | Task #19 | `api-gateway` | ✅ **ĐÃ HOÀN THÀNH** |
| **Phase 10**| Kiểm thử toàn bộ Reactor Build (`mvn test`) | Toàn hệ thống | Reactor | ✅ **ĐÃ HOÀN THÀNH** *(18/18 tests pass)* |
| **Phase 11**| Chuẩn hóa API Contract cho Next.js Frontend | Task #20 | Frontend | 📋 **ĐÃ SẴN SÀNG ĐẶC TẢ** |

---

## 2. Chi tiết từng Phase Triển khai

---

### GIAI ĐOẠN A: TASK #18 - LẬP TRÌNH API TẠI `auth-service` (Port 8081)

#### ✅ Phase 1: Thiết kế DTOs (Java 21 Records)
* **Trạng thái:** ✅ **ĐÃ HOÀN THÀNH** *(Commit `2ff2c30`)*
* **Tệp tin:**
  - [`ResolveTenantRequest.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/request/ResolveTenantRequest.java): Validate `tenantCode` không trống, độ dài 3-50 ký tự, regex `^[a-zA-Z0-9\\-]+$`.
  - [`TenantInfoResponse.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/response/TenantInfoResponse.java): Chứa `tenantId`, `tenantCode`, `tenantName`, `status`, `createdAt` (chuẩn hóa không có field message thừa).

#### ✅ Phase 2: MapStruct Mapper
* **Trạng thái:** ✅ **ĐÃ HOÀN THÀNH** *(Commit `01b57b6`)*
* **Tệp tin:**
  - [`TenantMapper.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/mapper/TenantMapper.java): Ánh xạ từ `Tenant` Entity sang `TenantInfoResponse`.

#### ✅ Phase 3: Service Layer & Business Logic
* **Trạng thái:** ✅ **ĐÃ HOÀN THÀNH** *(Commit `6aec133`)*
* **Tệp tin:**
  - [`TenantResolutionService.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/service/TenantResolutionService.java)
  - [`TenantResolutionServiceImpl.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/service/impl/TenantResolutionServiceImpl.java)
* **Logic đã thực hiện:**
  - Chuẩn hóa: `.toLowerCase().trim()`.
  - Ném `ResourceNotFoundException` (404) nếu mã quán không tồn tại.
  - Ném `BadRequestException` (400) nếu trạng thái không phải `ACTIVE`.

#### ✅ Phase 4: Controller Layer & API Envelope
* **Trạng thái:** ✅ **ĐÃ HOÀN THÀNH** *(Commit `3c5bd62`)*
* **Tệp tin:** [`TenantResolutionController.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/TenantResolutionController.java)
* **Endpoint:** `POST /api/v1/auth/tenants/resolve` bọc trong `ApiResponse.success(response, "Store verified successfully")`.

#### ✅ Phase 5: Service Layer Automated Unit Tests
* **Trạng thái:** ✅ **ĐÃ HOÀN THÀNH** *(5 test cases pass 100%)*
* **Tệp tin:** [`TenantResolutionServiceTest.java`](file:///d:/bf-backend-core/auth-service/src/test/java/com/bf/auth/service/TenantResolutionServiceTest.java)
* **5 Kịch bản kiểm thử đã thực hiện:**
  1. `resolveTenant_Success`: Quán `ACTIVE` $\rightarrow$ Trả về thông tin cửa hàng đầy đủ.
  2. `resolveTenant_CaseInsensitiveAndTrimmed`: Nhập hoa/thường kèm khoảng trắng (`  TraSuaTac  `) $\rightarrow$ Chuẩn hóa và tìm thấy.
  3. `resolveTenant_NotFound`: Quán không tồn tại $\rightarrow$ Ném `ResourceNotFoundException` (404).
  4. `resolveTenant_StoreInactive`: Quán `INACTIVE` $\rightarrow$ Ném `BadRequestException` (400).
  5. `resolveTenant_StoreSuspended`: Quán `SUSPENDED` $\rightarrow$ Ném `BadRequestException` (400).

---

### GIAI ĐOẠN B: TASK #19 - CẤU HÌNH GATEWAY ROUTE, CORS & SECURITY TẠI `api-gateway` (Port 8080)

#### ✅ Phase 6: Khởi tạo module `api-gateway` & Main Application Class
* **Trạng thái:** ✅ **ĐÃ HOÀN THÀNH**
* **Mục tiêu:** Biến thư mục `api-gateway` thành một Spring Cloud Gateway application hoàn chỉnh.
* **Tệp tin đã thực hiện:**
  - [`api-gateway/pom.xml`](file:///d:/bf-backend-core/api-gateway/pom.xml): Thêm `spring-cloud-starter-gateway-server-webflux`.
  - [`ApiGatewayApplication.java`](file:///d:/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/ApiGatewayApplication.java): Class chứa `@SpringBootApplication` và `main`. Đã biên dịch BUILD SUCCESS.

#### ✅ Phase 7: Cấu hình Gateway Route sang `auth-service`
* **Trạng thái:** ✅ **ĐÃ HOÀN THÀNH**
* **Tệp tin:** [`api-gateway/src/main/resources/application.yml`](file:///d:/bf-backend-core/api-gateway/src/main/resources/application.yml)
* **Định tuyến:**
  - Route ID `auth-service`: Định tuyến toàn bộ `/api/v1/auth/**` sang `http://localhost:8081`. Tiêu chuẩn, rõ ràng, không dùng alias dư thừa.

#### ✅ Phase 8: Cấu hình Global CORS Filter cho Next.js Frontend
* **Trạng thái:** ✅ **ĐÃ HOÀN THÀNH**
* **Tệp tin:** [`api-gateway/src/main/resources/application.yml`](file:///d:/bf-backend-core/api-gateway/src/main/resources/application.yml)
* **Cấu hình CORS:**
  - `allowedOrigins`: `http://localhost:3000`, `http://127.0.0.1:3000`
  - `allowedMethods`: `GET, POST, PUT, DELETE, PATCH, OPTIONS`
  - `allowedHeaders`: `*` (hỗ trợ `Content-Type`, `Authorization`, `X-Tenant-Id`)
  - `allowCredentials`: `true`
  - `maxAge`: `3600` giây (cache preflight tối ưu thiết bị POS)

#### ✅ Phase 9: Thiết lập Security & Public Route Whitelist
* **Trạng thái:** ✅ **ĐÃ HOÀN THÀNH**
* **Nguyên tắc bảo mật:** Các route `/api/v1/auth/**` (đặc biệt là tenant resolution `POST /api/v1/auth/tenants/resolve`, register, login) là **Public Routes**. Gateway cho phép request đi thẳng qua đến `auth-service` mà không yêu cầu JWT Bearer token.

---

### GIAI ĐOẠN C: TASK #20 & KIỂM THỬ HỆ THỐNG

#### ✅ Phase 10: Kiểm thử toàn bộ Reactor Build (`mvn test`)
* **Trạng thái:** ✅ **ĐÃ HOÀN THÀNH** *(18/18 tests pass 100%)*
* **Lệnh đã thực hiện:** `./mvnw test -pl api-gateway,auth-service`
* **Kết quả:**
  - `api-gateway`: 3/3 tests pass (`contextLoads`, `shouldRegisterAuthRoutes`, `shouldConfigureGlobalCors`).
  - `auth-service`: 15/15 tests pass (`StaffServiceTest`, `TenantRegistrationServiceTest`, `TenantResolutionServiceTest`).
  - Reactor Build: **SUCCESS**.

#### 📋 Phase 11: Đặc tả API Contract cho Next.js Frontend (Task #20)
* **Trạng thái:** 📋 **ĐÃ SẴN SÀNG ĐẶC TẢ**
* **Mục tiêu:** Frontend Next.js gọi vào cổng Gateway `8080`, lưu LocalStorage và điều hướng.
* **Đặc tả Contract:**
  - **URL:** `POST http://localhost:8080/api/v1/auth/tenants/resolve`
  - **Body:** `{ "tenantCode": "trasuatac" }`
  - **Response:**
    ```json
    {
      "success": true,
      "code": 200,
      "message": "Store verified successfully",
      "data": {
        "tenantId": "e27bb998-7c2b-4c71-a7a3-e857f2a35349",
        "tenantCode": "trasuatac",
        "tenantName": "Trà Sữa Tắc 1986",
        "status": "ACTIVE",
        "createdAt": "2026-10-08T00:55:00Z"
      }
    }
    ```
  - **Client Storage:**
    ```javascript
    localStorage.setItem('tenant_id', res.data.tenantId);
    localStorage.setItem('tenant_code', res.data.tenantCode);
    localStorage.setItem('tenant_name', res.data.tenantName);
    router.push('/auth/login-staff'); // Chuyển sang Chặng 2 (US-04)
    ```
