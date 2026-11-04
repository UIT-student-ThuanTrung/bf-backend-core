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

Dựa trên [`auth-service/build.gradle`](../../auth-service/build.gradle):
- **Core Web & Data:** `spring-boot-starter-web`, `spring-boot-starter-data-jpa`.
- **Thư viện dùng chung:** `project(':common-library')` (cung cấp [`TenantContextHolder`](../../common-library/src/main/java/com/bf/common/multitenancy/TenantContextHolder.java) quản lý context đa khách thuê an toàn).
- **Bảo mật & Cấp phát JWT:** `spring-boot-starter-security`, `spring-security-oauth2-jose` (Nimbus JOSE JWT ký số RSA-256).
- **Validation:** `spring-boot-starter-validation` (Jakarta Bean Validation).
- **Mã hóa mật khẩu:** `BCryptPasswordEncoder` dùng cho mật khẩu chủ quán và mã PIN nhân viên.
- **Cơ sở dữ liệu:** PostgreSQL driver, Flyway Migration (`flyway-core`, `flyway-database-postgresql`).
- **Mapping:** MapStruct 1.6.0 (`StaffMapper`, `TenantMapper`, `TenantRegistrationMapper`).
- **Tài liệu API:** `springdoc-openapi-starter-webmvc-ui` (OpenAPI spec tại `/v3/api-docs`).

---

## 3. Cơ Sở Dữ Liệu & Lược Đồ Thực Thể (Data Model)

Dịch vụ sở hữu cơ sở dữ liệu độc lập **`auth_db`**. Lược đồ thực thể được quản lý nghiêm ngặt qua các file Flyway migration (`V1` -> `V6`):

```mermaid
erDiagram
    tenants ||--o{ users : "staff belongs to"
    users ||--o{ tenants : "owner owns"
    users ||--o{ user_roles : "has"
    roles ||--o{ user_roles : "assigned to"
    users ||--o{ password_reset_tokens : "requests"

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

    password_reset_tokens {
        UUID id PK
        UUID user_id FK "Liên kết tới users.id"
        VARCHAR token_hash "SHA-256 hash của reset token"
        TIMESTAMP expiry_date "Hết hạn sau 30 phút"
        BOOLEAN used "Đã sử dụng hay chưa"
        TIMESTAMP created_at
    }
```

### Các Entity Chính:
- [`User.java`](../../auth-service/src/main/java/com/bf/auth/entity/User.java): Chứa thông tin người dùng (cả chủ quán và nhân viên). Hỗ trợ các enum [`UserStatus`](../../auth-service/src/main/java/com/bf/auth/entity/enums/UserStatus.java) (`ACTIVE`, `INACTIVE`, `PENDING_STORE`).
- [`Tenant.java`](../../auth-service/src/main/java/com/bf/auth/entity/Tenant.java): Đại diện cho cửa hàng kinh doanh. Quản lý trạng thái qua [`TenantStatus`](../../auth-service/src/main/java/com/bf/auth/entity/enums/TenantStatus.java) (`ACTIVE`, `INACTIVE`, `SUSPENDED`).
- [`Role.java`](../../auth-service/src/main/java/com/bf/auth/entity/Role.java) & [`UserRole.java`](../../auth-service/src/main/java/com/bf/auth/entity/UserRole.java): Bảng phân quyền người dùng.
- [`PasswordResetToken.java`](../../auth-service/src/main/java/com/bf/auth/entity/PasswordResetToken.java): Quản lý token khôi phục mật khẩu một lần (single-use), băm SHA-256 an toàn và tự hủy sau 30 phút.

---

## 4. Danh Sách API Endpoints & Request / Response Contracts

Toàn bộ response API đều được đóng gói theo chuẩn Envelope [`ApiResponse<T>`](../../common-library/src/main/java/com/bf/common/dto/ApiResponse.java):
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
- **Controller:** [`TenantRegistrationController.java#L36`](../../auth-service/src/main/java/com/bf/auth/controller/TenantRegistrationController.java#L36)
- **Request Body:** [`RegisterAccountRequest`](../../auth-service/src/main/java/com/bf/auth/dto/request/RegisterAccountRequest.java)
  ```json
  {
    "email": "owner@trasuatac.com",
    "phone": "0901234567",
    "fullName": "Nguyễn Văn Chủ"
  }
  ```
- **Response Data:** [`RegisterAccountResponse`](../../auth-service/src/main/java/com/bf/auth/dto/response/RegisterAccountResponse.java) (`userId`, `email`, `phone`, `fullName`, `status: "PENDING_STORE"`).

### 4.2. Khởi tạo gian hàng & Kích hoạt tài khoản (Bước 2)
- **Endpoint:** `POST /api/v1/auth/registration/store`
- **Controller:** [`TenantRegistrationController.java#L51`](../../auth-service/src/main/java/com/bf/auth/controller/TenantRegistrationController.java#L51)
- **Request Body:** [`CreateStoreRequest`](../../auth-service/src/main/java/com/bf/auth/dto/request/CreateStoreRequest.java)
  ```json
  {
    "ownerId": "b1a1... (UUID bước 1)",
    "tenantCode": "trasuatac",
    "tenantName": "Trà Sữa Tắc Chi Nhánh 1",
    "password": "SecurePassword123"
  }
  ```
- **Response Data:** [`CreateStoreResponse`](../../auth-service/src/main/java/com/bf/auth/dto/response/CreateStoreResponse.java) (`tenantId`, `tenantCode`, `tenantName`, `ownerId`, `userStatus: "ACTIVE"`).

### 4.3. Xác định gian hàng trên thiết bị dùng chung (POS/KDS)
- **Endpoint:** `POST /api/v1/auth/tenants/resolve`
- **Controller:** [`TenantResolutionController.java#L33`](../../auth-service/src/main/java/com/bf/auth/controller/TenantResolutionController.java#L33)
- **Request Body:** [`ResolveTenantRequest`](../../auth-service/src/main/java/com/bf/auth/dto/request/ResolveTenantRequest.java)
  ```json
  {
    "tenantCode": "trasuatac"
  }
  ```
- **Response Data:** [`TenantInfoResponse`](../../auth-service/src/main/java/com/bf/auth/dto/response/TenantInfoResponse.java) (`tenantId`, `tenantCode`, `tenantName`, `status: "ACTIVE"`).

### 4.4. Tạo tài khoản nhân viên nội bộ (Staff PIN)
- **Endpoint:** `POST /api/v1/auth/staffs`
- **Headers:** `X-Tenant-Id: <UUID gian hàng>`
- **Controller:** [`StaffController.java#L35`](../../auth-service/src/main/java/com/bf/auth/controller/StaffController.java#L35)
- **Request Body:** [`CreateStaffRequest`](../../auth-service/src/main/java/com/bf/auth/dto/request/CreateStaffRequest.java)
  ```json
  {
    "username": "thuong",
    "pin": "1234",
    "fullName": "Nguyễn Thị Thương",
    "role": "CASHIER"
  }
  ```
- **Response Data:** [`StaffResponse`](../../auth-service/src/main/java/com/bf/auth/dto/response/StaffResponse.java) (`userId`, `tenantId`, `username`, `fullName`, `roleCode`, `status: "ACTIVE"`).

### 4.5. Đăng nhập nhân viên ca làm việc (Staff Login PIN)
- **Endpoint:** `POST /api/v1/auth/staffs/login`
- **Headers:** `X-Tenant-Id: <UUID gian hàng>`
- **Controller:** [`StaffController.java#L47`](../../auth-service/src/main/java/com/bf/auth/controller/StaffController.java#L47)
- **Request Body:** [`StaffLoginRequest`](../../auth-service/src/main/java/com/bf/auth/dto/request/StaffLoginRequest.java)
  ```json
  {
    "username": "thuong",
    "pin": "1234"
  }
  ```
- **Response Data:** [`StaffLoginResponse`](../../auth-service/src/main/java/com/bf/auth/dto/response/StaffLoginResponse.java)
  ```json
  {
    "userId": "d748f2a5-48b6-4903-8d6f-21142512a865",
    "tenantId": "c3e7f4c0-78a1-43e5-8f67-8d76e731b791",
    "username": "thuong",
    "fullName": "Nguyễn Thị Thương",
    "roleCode": "CASHIER",
    "status": "ACTIVE",
    "authenticatedAt": "2026-10-12T15:30:00Z",
    "accessToken": "eyJhbGciOiJSUzI1NiIsImtpZCI6ImJmLWF1dGgta2V5LXYxIiwidHlwIjoiSldUIn0...",
    "tokenType": "Bearer",
    "expiresIn": 28800
  }
  ```

### 4.6. Truy vấn danh sách Public Key xác thực JWT (JWKS Endpoint)
- **Endpoint:** `GET /.well-known/jwks.json` hoặc `GET /api/v1/auth/.well-known/jwks.json`
- **Controller:** [`JwksController.java`](../../auth-service/src/main/java/com/bf/auth/controller/JwksController.java)
- **Mục đích:** Cung cấp chuẩn JSON Web Key Set (JWKS) cho API Gateway và các Resource Service khác (`catalog-service`, `order-service`) tự động tải và cache Public Key để xác minh chữ ký token mà không cần chia sẻ Private Key.
- **Response Example:**
  ```json
  {
    "keys": [
      {
        "kty": "RSA",
        "use": "sig",
        "alg": "RS256",
        "kid": "bf-auth-key-v1",
        "n": "u18dK7...",
        "e": "AQAB"
      }
    ]
  }
  ```

### 4.7. Đăng nhập Web Admin cho Chủ cửa hàng (US-20 - Owner Login)
- **Endpoint:** `POST /api/v1/auth/login`
- **Controller:** [`OwnerAuthController.java`](../../auth-service/src/main/java/com/bf/auth/controller/OwnerAuthController.java)
- **Request Body:** [`OwnerLoginRequest`](../../auth-service/src/main/java/com/bf/auth/dto/request/OwnerLoginRequest.java)
  ```json
  {
    "email": "owner@trasuatac.com",
    "password": "SecurePassword123@",
    "tenantId": "optional-uuid-nếu-muốn-chỉ-định-trực-tiếp-quán"
  }
  ```
- **Cơ chế bảo vệ:** 
  - Khóa tạm tài khoản (Temporary Lockout) sau 5 lần nhập sai liên tiếp trong 15 phút qua Redis `login:attempts:{email}` và `login:lockout:{email}`.
  - Tự động chọn chi nhánh đầu tiên nếu chủ quán sở hữu nhiều chi nhánh mà không chỉ định `tenantId`.
  - Trả về danh sách toàn bộ gian hàng trực thuộc (`availableTenants`) để hỗ trợ chuyển đổi chi nhánh trên Web Admin.

### 4.8. Chuyển đổi gian hàng làm việc (US-20 - Switch Tenant)
- **Endpoint:** `POST /api/v1/auth/switch-tenant`
- **Quyền hạn:** Yêu cầu Header `Authorization: Bearer <Token>` với vai trò `OWNER`.
- **Controller:** [`OwnerAuthController.java`](../../auth-service/src/main/java/com/bf/auth/controller/OwnerAuthController.java)
- **Request Body:** [`SwitchTenantRequest`](../../auth-service/src/main/java/com/bf/auth/dto/request/SwitchTenantRequest.java)
  ```json
  {
    "tenantId": "c0a80123-0000-0000-0000-000000000002"
  }
  ```
- **Response:** Phát hành JWT mới mang claim `tenant_id` của gian hàng mục tiêu.

### 4.9. Yêu cầu khôi phục mật khẩu qua Email (US-20 - Forgot Password)
- **Endpoint:** `POST /api/v1/auth/forgot-password` (Public Endpoint)
- **Request Body:** [`ForgotPasswordRequest`](../../auth-service/src/main/java/com/bf/auth/dto/request/ForgotPasswordRequest.java)
  ```json
  {
    "email": "owner@trasuatac.com"
  }
  ```
- **Cơ chế an ninh:** 
  - **Anti-Enumeration:** Phản hồi thông báo chung thành công ngay cả khi email không tồn tại trong hệ thống.
  - Sinh token ngẫu nhiên độ an toàn cao (`SecureRandom` Base64 URL-safe), băm SHA-256 lưu trong bảng `password_reset_tokens` với hạn 30 phút.
  - Gửi email kèm liên kết khôi phục tới hòm thư chủ cửa hàng.

### 4.10. Kiểm tra hiệu lực Token đặt lại mật khẩu (US-20 - Validate Reset Token)
- **Endpoint:** `GET /api/v1/auth/reset-password/validate?token={token}`
- **Response:** Trả về `{ "valid": true/false, "message": "..." }` để Web Admin kiểm tra trước khi hiển thị form nhập mật khẩu mới.

### 4.11. Đặt lại mật khẩu mới & Thu hồi mọi phiên cũ (US-20 - Reset Password)
- **Endpoint:** `POST /api/v1/auth/reset-password`
- **Request Body:** [`ResetPasswordRequest`](../../auth-service/src/main/java/com/bf/auth/dto/request/ResetPasswordRequest.java)
  ```json
  {
    "token": "raw-token-from-email-link",
    "newPassword": "NewStrongPassword123@"
  }
  ```
- **Cơ chế an toàn:**
  - Token một lần (single-use): Đánh dấu `used = true` ngay sau khi cập nhật.
  - Cập nhật mật khẩu băm BCrypt mới cho người dùng.
  - Reset bộ đếm lỗi đăng nhập của email.
  - **Global Session Revocation:** Ghi `blacklist:user:{userId}:revoked_at = NOW` lên Redis với TTL bằng hạn JWT. Toàn bộ token JWT đã phát hành cho tài khoản này trước thời điểm đổi mật khẩu sẽ bị API Gateway từ chối ngay lập tức với mã 401 Unauthorized.

### 4.12. Xác thực SUPER_ADMIN & Bắt buộc 2FA (US-58 - Platform Admin Auth)
- **Controller:** [`PlatformAuthController.java`](../../auth-service/src/main/java/com/bf/auth/controller/PlatformAuthController.java)
- **Đăng nhập bước 1:** `POST /api/v1/platform/auth/login`
  - Nhận `usernameOrEmail` & `password`. Nếu đúng mật khẩu và đã cấu hình 2FA -> Trả về `tempToken` (TTL 5 phút).
- **Xác thực bước 2:** `POST /api/v1/platform/auth/verify-2fa`
  - Nhận `tempToken` và `totpCode` (6 số RFC 6238). Xác thực đúng -> Cấp RSA-256 JWT `role = SUPER_ADMIN`.
- **Cấu hình 2FA (TOTP):**
  - `POST /api/v1/platform/auth/2fa/setup`: Sinh Base32 Secret và URI `otpauth://totp/...` cho Google Authenticator.
  - `POST /api/v1/platform/auth/2fa/enable`: Xác nhận mã OTP đầu tiên để kích hoạt `twoFactorEnabled = true`.

### 4.13. Quản lý danh sách gian hàng & Chỉ số nền tảng (US-58 - Tenant Management)
- **Controller:** [`PlatformTenantController.java`](../../auth-service/src/main/java/com/bf/auth/controller/PlatformTenantController.java)
- **Phân quyền:** Yêu cầu quyền `ROLE_SUPER_ADMIN`.
- **Tra cứu danh sách:** `GET /api/v1/platform/tenants?search={keyword}&status={status}&plan={plan}&page=0&size=20`
  - Tìm kiếm linh hoạt theo mã gian hàng, tên quán, SĐT hoặc email chủ quán.
  - Trả về [`PageResponse<TenantPlatformSummaryResponse>`](../../auth-service/src/main/java/com/bf/auth/dto/response/PageResponse.java). Không chứa password/PIN (AC-6 Zero-Knowledge).
- **Thống kê chỉ số:** `GET /api/v1/platform/tenants/metrics`
  - Thống kê tổng số tenant, số đang hoạt động, số bị khóa, số ngưng hoạt động và phân bổ theo gói dịch vụ (`FREE_TRIAL`, `STARTER`, `GROWTH`, `ENTERPRISE`).
- **Xem chi tiết:** `GET /api/v1/platform/tenants/{tenantId}`
  - Chi tiết gian hàng, thông tin liên hệ chủ quán, trạng thái phiên hỗ trợ kỹ thuật đang mở.
- **Khóa / Mở khóa:** `PUT /api/v1/platform/tenants/{tenantId}/status`
  - Khi khóa (`SUSPENDED` / `INACTIVE`): Ghi `blacklist:tenant:{tenantId}:revoked_at = NOW` lên Redis (TTL 24h). Mọi terminal POS và nhân viên của quán bị Gateway từ chối tức thì với mã 403 Forbidden.
  - Ghi nhật ký kiểm toán `PlatformAuditLog` (`AuditAction.TENANT_LOCK` / `AuditAction.TENANT_UNLOCK`).
- **Thay đổi gói cước:** `PUT /api/v1/platform/tenants/{tenantId}/subscription`
  - Cập nhật gói dịch vụ và thời hạn hết hạn. Tự động ghi audit log `AuditAction.CHANGE_SUBSCRIPTION_PLAN`.

### 4.14. Động cơ ủy quyền truy cập hỗ trợ gian hàng (US-58 - Delegated Support Access)
- **Controller:** [`PlatformTenantController.java`](../../auth-service/src/main/java/com/bf/auth/controller/PlatformTenantController.java)
- **Cấp quyền truy cập:** `POST /api/v1/platform/tenants/{tenantId}/support-access`
  - Bắt buộc cung cấp: `ticketNumber`, `reason`, `durationMinutes` (15 đến 120 phút), `consentBasis` và `consentVerified = true`.
  - Sinh JWT ủy quyền đặc biệt mang `tenant_id` của gian hàng mục tiêu kèm claim `is_support_access = true`, `support_ticket`, `support_session_id`.
  - Lưu bản ghi vào bảng `tenant_support_access_logs` và ghi audit log `AuditAction.SUPPORT_ACCESS_GRANTED`.
- **Tra cứu phiên hỗ trợ:** `GET /api/v1/platform/tenants/{tenantId}/support-sessions`
  - Lấy lịch sử tất cả các phiên hỗ trợ kỹ thuật vào quán.
- **Thu hồi sớm phiên hỗ trợ:** `DELETE /api/v1/platform/tenants/{tenantId}/support-sessions/{sessionId}`
  - Cập nhật `revoked_at` và ghi audit log `AuditAction.SUPPORT_ACCESS_REVOKED`.

---

## 5. Xử Lý Ngoại Lệ Tập Trung (Exception Handling)

Dịch vụ sử dụng [`GlobalExceptionHandler.java`](../../auth-service/src/main/java/com/bf/auth/exception/GlobalExceptionHandler.java) để chuẩn hóa mọi lỗi nghiệp vụ và bảo mật:

| Tên Ngoại Lệ | HTTP Status | Trường hợp kích hoạt |
| :--- | :--- | :--- |
| [`UnauthorizedException`](../../common-library/src/main/java/com/bf/common/exception/UnauthorizedException.java) | `HTTP 401 Unauthorized` | Nhân viên đăng nhập sai username, sai mã PIN 4 số, hoặc tài khoản đang bị khóa (`INACTIVE`). |
| [`ResourceNotFoundException`](../../common-library/src/main/java/com/bf/common/exception/ResourceNotFoundException.java) | `HTTP 404 Not Found` | Không tìm thấy mã quán (`tenantCode`), không tìm thấy `tenantId` hoặc `ownerId`. |
| [`DuplicateResourceException`](../../common-library/src/main/java/com/bf/common/exception/DuplicateResourceException.java) | `HTTP 409 Conflict` | Trùng Email/Số điện thoại chủ quán, trùng `tenantCode` đã có người đăng ký, hoặc trùng `username` nhân viên **trong cùng cửa hàng**. |
| [`BadRequestException`](../../common-library/src/main/java/com/bf/common/exception/BadRequestException.java) | `HTTP 400 Bad Request` | Cửa hàng bị `INACTIVE` khi cố thêm nhân viên hoặc xác thực, hoặc dữ liệu nghiệp vụ không hợp lệ. |
| `MethodArgumentNotValidException` | `HTTP 400 Bad Request` | Dữ liệu vi phạm Bean Validation (Ví dụ: PIN không đúng 4 chữ số, email sai format). |

---

## 6. Cơ Chế Xác Thực JWT RSA-256 & Cấu Hình Môi Trường Production

Dịch vụ áp dụng cơ chế xác thực bất đối xứng **RSA-256 (RS256)**:
- **Ký số Token (Sign):** Thực hiện độc quyền tại `auth-service` bằng RSA Private Key 2048-bit.
- **Xác thực Token (Verify):** Thực hiện tại Central API Gateway hoặc các Resource Server thông qua RSA Public Key lấy từ JWKS endpoint.

### 6.1. Cấu Trúc Payload JWT Token (Claims)
Token phát hành chứa các claims tiêu chuẩn và claims nghiệp vụ đa người thuê:
```json
{
  "iss": "bf-auth-service",
  "sub": "d748f2a5-48b6-4903-8d6f-21142512a865",
  "aud": "bf-backend-platform",
  "iat": 1728747000,
  "exp": 1728775800,
  "jti": "e305f886-538a-4a6c-9a4d-f938b81309d4",
  "tenant_id": "c3e7f4c0-78a1-43e5-8f67-8d76e731b791",
  "role": "CASHIER",
  "username": "thuong",
  "full_name": "Nguyễn Thị Thương"
}
```

### 6.2. Hướng Dẫn Cấu Hình Môi Trường Production

Khi triển khai lên môi trường Production / Staging, cấu hình cặp khóa và tham số JWT được quản lý an toàn qua các **biến môi trường**:

| Tên biến môi trường | Mặc định (Local/Dev) | Ý nghĩa & Định dạng cấu hình Production |
| :--- | :--- | :--- |
| `JWT_ISSUER` | `bf-auth-service` | Tên định danh tổ chức phát hành token (ví dụ: `https://auth.businessplatform.com`). |
| `JWT_KEY_ID` | `bf-auth-key-v1` | Mã nhận diện phiên bản khóa trong JWKS (ví dụ: `bf-auth-key-2026-v1`). |
| `JWT_EXPIRATION_SECONDS` | `28800` (8 giờ) | Thời hạn hiệu lực của Access Token tính theo giây (hỗ trợ điều chỉnh theo ca trực của nhân viên). |
| `JWT_PRIVATE_KEY_PEM` | *(Trống)* | **Bắt buộc trên Production:** Chuỗi PEM đầy đủ của Private Key PKCS#8 (hoặc Base64 encode). |
| `JWT_PUBLIC_KEY_PEM` | *(Trống)* | **Bắt buộc trên Production:** Chuỗi PEM đầy đủ của Public Key X.509 (hoặc Base64 encode). |
| `JWT_PRIVATE_KEY_PATH`| `classpath:certs/private_key.pem` | Đường dẫn file Private Key (dùng fallback nếu không set `JWT_PRIVATE_KEY_PEM`). |
| `JWT_PUBLIC_KEY_PATH` | `classpath:certs/public_key.pem` | Đường dẫn file Public Key (dùng fallback nếu không set `JWT_PUBLIC_KEY_PEM`). |

> [!IMPORTANT]
> **Bảo mật tuyệt đối Private Key**:
> - Không commit Private Key production lên Git repository.
> - Trên môi trường Production / Kubernetes, nạp `JWT_PRIVATE_KEY_PEM` và `JWT_PUBLIC_KEY_PEM` từ Kubernetes Secret, AWS Secrets Manager, hoặc Vault.
> - `RsaKeyProvider` sẽ tự động ưu tiên nạp từ chuỗi biến môi trường `JWT_PRIVATE_KEY_PEM` / `JWT_PUBLIC_KEY_PEM`. Nếu để trống, hệ thống sẽ fallback về đường dẫn `classpath:certs/*.pem` phục vụ kiểm thử nội bộ.

### 6.3. Lệnh Sinh Cặp Khóa RSA 2048-bit Chuẩn Cho Production (OpenSSL)
Nếu cần sinh cặp khóa mới cho môi trường Production:
```bash
# 1. Sinh Private Key RSA 2048-bit (PKCS#8 format)
openssl genpkey -algorithm RSA -out private_key.pem -pkeyopt rsa_keygen_bits:2048

# 2. Trích xuất Public Key (X.509 SubjectPublicKeyInfo)
openssl rsa -pubout -in private_key.pem -out public_key.pem
```

### 6.4. Ví Dụ Cấu Hình Docker Compose / Kubernetes Secret

**Trong `docker-compose.prod.yml`:**
```yaml
services:
  auth-service:
    image: bf-auth-service:latest
    environment:
      - PORT=8083
      - DB_HOST=postgres
      - DB_NAME=auth_db
      - DB_USER=${DB_USER}
      - DB_PASSWORD=${DB_PASSWORD}
      - JWT_ISSUER=https://auth.businessplatform.com
      - JWT_KEY_ID=bf-auth-key-prod-2026
      - JWT_EXPIRATION_SECONDS=28800
      - JWT_PRIVATE_KEY_PEM=${PROD_JWT_PRIVATE_KEY_PEM}
      - JWT_PUBLIC_KEY_PEM=${PROD_JWT_PUBLIC_KEY_PEM}
```

---

## 7. Lệnh Khởi Chạy & Kiểm Thử

```bash
# Khởi chạy dịch vụ độc lập
.\gradlew.bat :auth-service:bootRun

# Chạy toàn bộ Unit & Controller Tests
.\gradlew.bat :auth-service:test
```


