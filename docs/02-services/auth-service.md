# 🔐 Dịch Vụ Định Danh & Quản Trị Gian Hàng (auth-service)

## 1. Giới Thiệu & Trách Nhiệm Nghiệp Vụ

**`auth-service`** (chạy tại cổng `8083`) là dịch vụ cốt lõi chịu trách nhiệm quản lý danh tính, phân quyền và mô hình đa khách thuê (Multi-tenancy) trong hệ sinh thái F&B SaaS `bf-backend-core`.

Trách nhiệm chính của dịch vụ:
1. **Đăng ký tài khoản chủ quán (US-01 - Bước 1):** Tiếp nhận thông tin cá nhân của chủ quán (Email, Số điện thoại, Họ tên).
2. **Khởi tạo và liên kết gian hàng (US-01 - Bước 2):** Tạo gian hàng mới với mã định danh duy nhất (`tenantCode`), kích hoạt tài khoản chủ quán và gán quyền sở hữu (`owner_id`).
3. **Hỗ trợ mô hình chuỗi (Multi-store Support):** Cho phép một chủ quán (`ownerId`) tạo và quản lý nhiều chi nhánh/cửa hàng khác nhau.
4. **Định danh cửa hàng trên thiết bị dùng chung (US-03 - Tenant Resolution):** Cung cấp API cho phép thiết bị POS/KDS tra cứu mã cửa hàng (`tenantCode`) và nhận diện `tenantId` hợp lệ.
5. **Quản lý tài khoản nhân viên nội bộ (US-02 - Staff Management):** Cho phép chủ quán tạo tài khoản cho nhân viên thu ngân, bếp, kho với username và mã PIN 4 số bảo mật.

---

## 2. Công Nghệ & Thư Viện Sử Dụng

Dựa trên [`auth-service/build.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/build.gradle):
- **Core Web & Data:** `spring-boot-starter-web`, `spring-boot-starter-data-jpa`.
- **Validation:** `spring-boot-starter-validation` (Jakarta Bean Validation).
- **Mã hóa:** `spring-security-crypto` (`BCryptPasswordEncoder` dùng cho mật khẩu chủ quán và mã PIN nhân viên).
- **Cơ sở dữ liệu:** PostgreSQL driver, Flyway Migration (`flyway-core`, `flyway-database-postgresql`).
- **Mapping:** MapStruct 1.6.0 (`StaffMapper`, `TenantMapper`, `TenantRegistrationMapper`).
- **Tài liệu API:** `springdoc-openapi-starter-webmvc-ui` (OpenAPI spec tại `/v3/api-docs`).

---

## 3. Cơ Sở Dữ Liệu & Lược Đồ Thực Thể (Data Model)

Dịch vụ sở hữu cơ sở dữ liệu độc lập **`auth_db`**. Lược đồ thực thể được quản lý nghiêm ngặt qua 4 file Flyway migration:

```mermaid
erDiagram
    tenants ||--o{ users : "staff belongs to"
    users ||--o{ tenants : "owner owns"
    users ||--o{ user_roles : "has"
    roles ||--o{ user_roles : "assigned to"

    tenants {
        UUID id PK
        VARCHAR tenant_code UK "Mã quán (e.g. trasuatac)"
        VARCHAR tenant_name
        VARCHAR status "ACTIVE / INACTIVE"
        UUID owner_id FK "Liên kết tới users.id"
        TIMESTAMP created_at
    }

    users {
        UUID id PK
        UUID tenant_id FK "Nullable cho chủ quán chưa gán quán"
        VARCHAR username "Tên đăng nhập"
        VARCHAR email "Email chủ quán"
        VARCHAR phone "Số điện thoại"
        VARCHAR password_hash "BCrypt Hash"
        VARCHAR full_name
        VARCHAR role_code "OWNER, CASHIER, KITCHEN, STOREKEEPER"
        VARCHAR status "ACTIVE, INACTIVE, PENDING_STORE"
        TIMESTAMP created_at
    }

    roles {
        UUID id PK
        VARCHAR role_code UK
        VARCHAR role_name
    }

    user_roles {
        UUID id PK
        UUID user_id FK
        UUID role_id FK
    }
```

### Các Entity Chính:
- [`User.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/entity/User.java): Chứa thông tin người dùng (cả chủ quán và nhân viên). Hỗ trợ các enum [`UserStatus`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/entity/enums/UserStatus.java) (`ACTIVE`, `INACTIVE`, `PENDING_STORE`).
- [`Tenant.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/entity/Tenant.java): Đại diện cho cửa hàng kinh doanh. Quản lý trạng thái qua [`TenantStatus`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/entity/enums/TenantStatus.java) (`ACTIVE`, `INACTIVE`, `SUSPENDED`).
- [`Role.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/entity/Role.java) & [`UserRole.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/entity/UserRole.java): Bảng phân quyền người dùng.

---

## 4. Danh Sách API Endpoints & Request / Response Contracts

Toàn bộ response API đều được đóng gói theo chuẩn Envelope [`ApiResponse<T>`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/response/ApiResponse.java):
```json
{
  "success": true,
  "message": "Thông báo kết quả",
  "data": { ... },
  "timestamp": "2026-10-12T12:00:00Z"
}
```

### 4.1. Đăng ký tài khoản cá nhân chủ quán (Bước 1)
- **Endpoint:** `POST /api/v1/auth/registration/account`
- **Controller:** [`TenantRegistrationController.java#L36`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/TenantRegistrationController.java#L36)
- **Request Body:** [`RegisterAccountRequest`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/request/RegisterAccountRequest.java)
  ```json
  {
    "email": "owner@trasuatac.com",
    "phone": "0901234567",
    "fullName": "Nguyễn Văn Chủ"
  }
  ```
- **Response Data:** [`RegisterAccountResponse`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/response/RegisterAccountResponse.java) (`userId`, `email`, `phone`, `fullName`, `status: "PENDING_STORE"`).

### 4.2. Khởi tạo gian hàng & Kích hoạt tài khoản (Bước 2)
- **Endpoint:** `POST /api/v1/auth/registration/store`
- **Controller:** [`TenantRegistrationController.java#L51`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/TenantRegistrationController.java#L51)
- **Request Body:** [`CreateStoreRequest`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/request/CreateStoreRequest.java)
  ```json
  {
    "ownerId": "b1a1... (UUID bước 1)",
    "tenantCode": "trasuatac",
    "tenantName": "Trà Sữa Tắc Chi Nhánh 1",
    "password": "SecurePassword123"
  }
  ```
- **Response Data:** [`CreateStoreResponse`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/response/CreateStoreResponse.java) (`tenantId`, `tenantCode`, `tenantName`, `ownerId`, `userStatus: "ACTIVE"`).

### 4.3. Xác định gian hàng trên thiết bị dùng chung (POS/KDS)
- **Endpoint:** `POST /api/v1/auth/tenants/resolve`
- **Controller:** [`TenantResolutionController.java#L33`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/TenantResolutionController.java#L33)
- **Request Body:** [`ResolveTenantRequest`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/request/ResolveTenantRequest.java)
  ```json
  {
    "tenantCode": "trasuatac"
  }
  ```
- **Response Data:** [`TenantInfoResponse`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/response/TenantInfoResponse.java) (`tenantId`, `tenantCode`, `tenantName`, `status: "ACTIVE"`).

### 4.4. Tạo tài khoản nhân viên nội bộ (Staff PIN)
- **Endpoint:** `POST /api/v1/auth/staffs`
- **Headers:** `X-Tenant-Id: <UUID gian hàng>`
- **Controller:** [`StaffController.java#L35`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/StaffController.java#L35)
- **Request Body:** [`CreateStaffRequest`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/request/CreateStaffRequest.java)
  ```json
  {
    "username": "thuong",
    "pin": "1234",
    "fullName": "Nguyễn Thị Thương",
    "role": "CASHIER"
  }
  ```
- **Response Data:** [`StaffResponse`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/response/StaffResponse.java) (`userId`, `tenantId`, `username`, `fullName`, `roleCode`, `status: "ACTIVE"`).

### 4.5. Đăng nhập nhân viên ca làm việc (Staff Login PIN)
- **Endpoint:** `POST /api/v1/auth/staffs/login`
- **Headers:** `X-Tenant-Id: <UUID gian hàng>`
- **Controller:** [`StaffController.java#L47`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/StaffController.java#L47)
- **Request Body:** [`StaffLoginRequest`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/request/StaffLoginRequest.java)
  ```json
  {
    "username": "thuong",
    "pin": "1234"
  }
  ```
- **Response Data:** [`StaffLoginResponse`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/response/StaffLoginResponse.java) (`userId`, `tenantId`, `username`, `fullName`, `roleCode`, `status: "ACTIVE"`, `authenticatedAt`).

---

## 5. Xử Lý Ngoại Lệ Tập Trung (Exception Handling)

Dịch vụ sử dụng [`GlobalExceptionHandler.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/exception/GlobalExceptionHandler.java) để chuẩn hóa mọi lỗi nghiệp vụ và bảo mật:

| Tên Ngoại Lệ | HTTP Status | Trường hợp kích hoạt |
| :--- | :--- | :--- |
| [`UnauthorizedException`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/exception/UnauthorizedException.java) | `HTTP 401 Unauthorized` | Nhân viên đăng nhập sai username, sai mã PIN 4 số, hoặc tài khoản đang bị khóa (`INACTIVE`). |
| [`ResourceNotFoundException`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/exception/ResourceNotFoundException.java) | `HTTP 404 Not Found` | Không tìm thấy mã quán (`tenantCode`), không tìm thấy `tenantId` hoặc `ownerId`. |
| [`DuplicateResourceException`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/exception/DuplicateResourceException.java) | `HTTP 409 Conflict` | Trùng Email/Số điện thoại chủ quán, trùng `tenantCode` đã có người đăng ký, hoặc trùng `username` nhân viên **trong cùng cửa hàng**. |
| [`BadRequestException`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/exception/BadRequestException.java) | `HTTP 400 Bad Request` | Cửa hàng bị `INACTIVE` khi cố thêm nhân viên hoặc xác thực, hoặc dữ liệu nghiệp vụ không hợp lệ. |
| `MethodArgumentNotValidException` | `HTTP 400 Bad Request` | Dữ liệu vi phạm Bean Validation (Ví dụ: PIN không đúng 4 chữ số, email sai format). |

---

## 6. Lệnh Khởi Chạy & Kiểm Thử

```bash
# Khởi chạy dịch vụ độc lập
.\gradlew.bat :auth-service:bootRun

# Chạy toàn bộ Unit & Controller Tests
.\gradlew.bat :auth-service:test
```

