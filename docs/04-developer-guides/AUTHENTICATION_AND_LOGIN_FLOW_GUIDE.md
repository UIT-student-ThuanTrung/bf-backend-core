# Hướng dẫn Kỹ thuật: Luồng Xác thực, Đăng nhập & Phân quyền Hệ thống (Authentication & RBAC Guide)

Tài liệu này mô tả chi tiết toàn bộ kiến trúc luồng đăng nhập, cơ chế thẩm định token JWT RSA-256, phân quyền đa chi nhánh (Multi-branch Multi-tenant RBAC), các sự cố đã được sửa chữa và hướng dẫn vận hành chuẩn cho hệ thống `bf-backend-core`.

---

## 1. Kiến trúc Tổng quan Luồng Đăng nhập

```mermaid
sequenceDiagram
    autonumber
    actor Client as Client (Web / POS / Mobile)
    participant GW as API Gateway (Port 8080)
    participant Auth as Auth Service (Port 8083)
    participant Redis as Redis Cache / Blacklist
    participant Service as Microservice (Kitchen / Order / ...)

    Note over Client, Auth: 1. Giai đoạn Đăng nhập (Login Phase)
    Client->>GW: POST /api/v1/auth/login hoặc /staffs/login
    Note over GW: Whitelist route: Cho phép đi thẳng.<br/>Giữ lại X-Tenant-Id / X-Branch-Id (Staff)
    GW->>Auth: Forward request đăng nhập
    Auth->>Auth: Xác thực credentials (BCrypt / Mã PIN 4 số)
    Auth->>Auth: Nạp tenantId, branchId, roles từ DB
    Auth->>Auth: Ký JWT RSA-256 (Private Key)
    Auth-->>Client: Trả về accessToken + UserInfo + TenantInfo

    Note over Client, Service: 2. Giai đoạn Gọi API Nghiệp vụ (Protected Request Phase)
    Client->>GW: Request + Header `Authorization: Bearer <token>`
    GW->>GW: Giải mã chữ ký JWT qua JWKS (Public Key)
    GW->>Redis: Kiểm tra blacklist (Token revoked / User revoked / Tenant locked)
    Redis-->>GW: OK (Token hợp lệ)
    GW->>GW: Header Sanitization & Injection:<br/>Gán X-Internal-Secret, X-Tenant-Id, X-Branch-Id, X-User-Role, X-User-Id
    GW->>Service: Forward request kèm Internal Headers
    Service->>Service: InternalAuthFilter xác thực X-Internal-Secret
    Service->>Service: Nạp SecurityContextHolder (ROLE_*) & TenantContextHolder
    Service->>Service: Thực thi Business Logic (@PreAuthorize)
    Service-->>Client: Trả về dữ liệu kết quả (HTTP 200/201)
```

---

## 2. Chi tiết 2 Hình thức Đăng nhập

### 2.1. Đăng nhập Chủ quán / Quản trị viên (`POST /api/v1/auth/login`)
- **Đối tượng**: Chủ quán (`OWNER`), Quản trị nền tảng (`SUPER_ADMIN`).
- **Endpoint**: `http://localhost:8080/api/v1/auth/login` (hoặc trực tiếp `http://localhost:8083/api/v1/auth/login`).
- **Headers**: `Content-Type: application/json`.
- **Request Body**:
  ```json
  {
    "email": "chuanhahang@gmail.com",
    "password": "Password123"
  }
  ```
  > [!IMPORTANT]
  > Trường định danh là **`email`**, **không phải** `username`. Mật khẩu được mã hóa và đối soát bằng thuật toán BCrypt.
- **Xử lý phía backend (`OwnerAuthServiceImpl`)**:
  1. Kiểm tra tài khoản trong bảng `users` theo `email`.
  2. Xác thực mật khẩu qua `PasswordEncoder.matches()`.
  3. Tìm các gian hàng (tenant) mà người dùng sở hữu hoặc được phân quyền qua bảng `user_tenant_mappings`.
  4. Xác định tenant đang chọn (hoặc tenant đầu tiên nếu không truyền `tenantId`).
  5. Xác định chi nhánh mặc định (`is_default = true`) của tenant.
  6. Sinh token JWT RS256 chứa đầy đủ claims và trả về kèm thông tin chi tiết.

### 2.2. Đăng nhập Nhân viên theo Chi nhánh (`POST /api/v1/auth/staffs/login`)
- **Đối tượng**: Quản lý (`MANAGER`), Bếp/Bar (`KITCHEN`), Thu ngân (`CASHIER`), Phục vụ (`WAITER`).
- **Endpoint**: `http://localhost:8080/api/v1/auth/staffs/login`.
- **Headers bắt buộc**:
  - `Content-Type: application/json`
  - `X-Tenant-Id: <UUID của quán>` (bắt buộc để xác định nhân viên thuộc quán nào)
  - `X-Branch-Id: <UUID của chi nhánh>` (tùy chọn hoặc bắt buộc nếu quán có nhiều chi nhánh)
- **Request Body**:
  ```json
  {
    "username": "thu_ngan",
    "pin": "1234"
  }
  ```
- **Xử lý phía backend (`StaffServiceImpl`)**:
  1. Đọc `tenant_id` và `branch_id` từ header do client truyền.
  2. Tìm nhân viên theo `username` và `tenant_id` trong bảng `users`.
  3. Kiểm tra trạng thái tài khoản (`status == ACTIVE`).
  4. Xác thực mã PIN 4 số (được lưu dạng hash BCrypt trong trường `password_hash`).
  5. Kiểm tra chi nhánh làm việc:
     - Nếu nhân viên có `branch_id` cố định trong DB: Bắt buộc khớp với chi nhánh đăng nhập.
     - Nếu nhân viên là nhân viên đa chi nhánh (`branch_id == null`): Gán theo `X-Branch-Id` gửi lên.
  6. Sinh token JWT RS256 chứa `tenant_id`, `branch_id`, vai trò của nhân viên (`role: "CASHIER"`).

---

## 3. Cấu trúc Token JWT RSA-256 & Cơ chế Claims

Token được ký bằng thuật toán `RS256` với khóa bất đối xứng:
- **Private Key**: Đặt tại `auth-service` để ký token khi đăng nhập thành công.
- **Public Key**: Được công khai qua JWKS endpoint `GET /.well-known/jwks.json` (Key ID: `bf-auth-key-v1`) để `api-gateway` và các service thẩm định chữ ký.

### Cấu trúc Payload của Token:
```json
{
  "sub": "7f899839-ac09-4138-b6d2-a835bf9947a2",
  "iss": "bf-auth-service",
  "iat": 1795795267,
  "exp": 1795824067,
  "jti": "c98951a4-9285-4155-b9b3-dae98299cea6",
  "tenant_id": "f571c071-ea45-4954-a71a-8c426d3e675b",
  "branch_id": "d9a683bb-d8b4-4ff4-911c-b482f9f87873",
  "role": "OWNER",
  "roles": [
    "OWNER"
  ],
  "username": "chuanhahang@gmail.com",
  "full_name": "Chủ Nhà Hàng Demo"
}
```

---

## 4. Xử lý An ninh tại API Gateway (`JwtAuthGlobalFilter`)

API Gateway đóng vai trò lá chắn bảo mật duy nhất cho toàn bộ hệ thống:

1. **Whitelist Routes (Đường dẫn công khai)**:
   - `/api/v1/auth/login`, `/api/v1/auth/staffs/login`, `/api/v1/auth/registration/**`, `/.well-known/jwks.json`, `/v3/api-docs/**`, `/swagger-ui/**`.
   - Các route này được bỏ qua bước kiểm tra Bearer token.
2. **Ngoại lệ Giữ Header khi Đăng nhập Nhân viên (Sanitization Exception)**:
   ```java
   boolean isStaffLogin = "/api/v1/auth/staffs/login".equals(path);
   ServerHttpRequest sanitizedRequest = request.mutate()
           .headers(h -> {
               h.remove(HEADER_INTERNAL_SECRET);
               if (!isStaffLogin) {
                   h.remove(HEADER_TENANT_ID);
                   h.remove(HEADER_BRANCH_ID);
               }
               h.remove(HEADER_USER_ID);
               h.remove(HEADER_USER_ROLE);
               h.remove(HEADER_USER_NAME);
           })
           .build();
   ```
   > [!NOTE]
   > Với các request công khai thông thường, Gateway loại bỏ toàn bộ `X-Tenant-Id` và `X-Branch-Id` để chống client giả mạo. Tuy nhiên, với `/api/v1/auth/staffs/login`, Gateway giữ lại để truyền ngữ cảnh quán cho `auth-service` xác thực nhân viên.
3. **Thẩm định Token & Kiểm tra Thu hồi trên Redis**:
   - Thẩm định chữ ký RSA thông qua `ReactiveJwtDecoder` kết nối JWKS.
   - Kiểm tra `BLACKLIST_PREFIX + jti`: Nếu người dùng đã Logout $\rightarrow$ từ chối `401 Unauthorized`.
   - Kiểm tra `USER_REVOCATION_PREFIX + userId + ":revoked_at"`: Nếu token phát hành trước thời điểm đổi mật khẩu $\rightarrow$ từ chối `401 Unauthorized`.
   - Kiểm tra `TENANT_REVOCATION_PREFIX + tenantId + ":revoked_at"`: Nếu gian hàng bị quản trị viên khóa $\rightarrow$ từ chối `403 Forbidden`.
4. **Header Enrichment (Bơm dữ liệu chuẩn xuống Microservice)**:
   Sau khi giải mã token hợp lệ, Gateway xóa sạch header client và gán lại bằng dữ liệu chuẩn từ JWT:
   - `X-Internal-Secret: bf-internal-secret-token-2026`
   - `X-Tenant-Id: <tenant_id từ JWT>`
   - `X-Branch-Id: <branch_id từ JWT>`
   - `X-User-Id: <sub từ JWT>`
   - `X-User-Role: <role từ JWT>`
   - `X-User-Name: <full_name hoặc username từ JWT>`

---

## 5. Xác thực Nội bộ & Phân quyền tại Microservice (`InternalAuthFilter`)

Mọi microservice (`kitchen-service`, `order-service`, `catalog-service`, ...) đều tích hợp `InternalAuthFilter` từ `common-library`:

1. **Xác thực Khóa Bí mật Nội bộ (`X-Internal-Secret`)**:
   - Nếu request có `X-User-Id` hoặc `X-User-Role` nhưng thiếu hoặc sai `X-Internal-Secret`, request bị coi là tấn công giả mạo $\rightarrow$ từ chối ngay lập tức với mã `401 Unauthorized`.
2. **Nạp Ngữ cảnh Bảo mật (Security Context)**:
   ```java
   String authorityName = role.startsWith("ROLE_") ? role : "ROLE_" + role;
   List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(authorityName));
   UsernamePasswordAuthenticationToken authentication =
           new UsernamePasswordAuthenticationToken(userId, null, authorities);
   SecurityContextHolder.getContext().setAuthentication(authentication);
   ```
3. **Thực thi Phân quyền Method Security (`@PreAuthorize`)**:
   - `@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")`: Chỉ Chủ quán hoặc Quản lý chi nhánh được gọi.
   - `@PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")`: Bếp hoặc Quản lý được gọi.
   - `@PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER')")`: Thu ngân hoặc Quản lý được gọi.

---

## 6. Các Sự cố Luồng Đăng nhập Đã Được Khắc Phục

### Sự cố 1: Lỗi 400 Validation Failed khi Đăng nhập Chủ quán
- **Hiện tượng**: Gửi `{ "username": "chuanhahang@gmail.com", "password": "..." }` nhận mã `400 Bad Request` với thông báo `"email": "Email is required"`.
- **Nguyên nhân**: DTO `OwnerLoginRequest` yêu cầu trường `@NotBlank String email`.
- **Khắc phục**: Chuẩn hóa body của request đăng nhập thành `{ "email": "chuanhahang@gmail.com", "password": "Password123" }`.

### Sự cố 2: Kế thừa Token gây lỗi 403 Forbidden trong Test Suite Postman
- **Hiện tượng**: Các request của Chủ quán (tạo máy in 3.1, tạo khu vực bếp 0.8...) bị trả về `403 Forbidden: Access denied`.
- **Nguyên nhân**: Postman cài đặt kế thừa Auth cấp Collection bằng biến `{{authToken}}`. Khi bước đăng nhập Bếp (0.6) và Thu ngân (0.7) chạy, biến `authToken` bị ghi đè bởi token của Thu ngân (`CASHIER`). Dẫn đến các request tiếp theo của Chủ quán bị Postman tự động gửi token của Thu ngân lên server.
- **Khắc phục**:
  - Tắt kế thừa Auth cấp Collection (`auth.type = "noauth"`).
  - Khai báo biến token độc lập: `ownerToken`, `staffKitchenToken`, `staffCashierToken`.
  - Cấu hình từng request trong collection sử dụng đúng token theo vai trò.

### Sự cố 3: Token nhân viên thiếu `branch_id`
- **Hiện tượng**: Khi nhân viên Bếp hoặc Thu ngân đăng nhập, JWT không chứa `branch_id`, dẫn đến Gateway không truyền được `X-Branch-Id`, các nghiệp vụ lọc dữ liệu theo chi nhánh bị rỗng.
- **Nguyên nhân**: Bảng `users` trước đây chưa có cột lưu chi nhánh của nhân viên.
- **Khắc phục**:
  - Tạo migration `V11__add_branch_id_to_users.sql` bổ sung cột `branch_id`.
  - Nâng cấp `JwtTokenServiceImpl`: Ưu tiên đọc `staff.getBranchId()`, nếu chưa có sẽ fallback về chi nhánh mặc định của tenant.

### Sự cố 4: Quản lý (`MANAGER`) không tạo được tài khoản nhân viên
- **Hiện tượng**: Quản lý tạo nhân viên bị lỗi hoặc phải truyền thủ công `branchId`.
- **Nguyên nhân**: Thiếu cơ chế tự động gán chi nhánh theo ngữ cảnh người tạo.
- **Khắc phục**:
  - Nếu Quản lý gọi `POST /api/v1/auth/staffs` mà không truyền `branchId`, hệ thống tự động lấy `branchId` từ tài khoản Quản lý đang đăng nhập để gán cho nhân viên mới.
  - Chặn Quản lý gán nhân viên vào chi nhánh khác ngoài phạm vi quản lý của mình (`403 Forbidden`).
