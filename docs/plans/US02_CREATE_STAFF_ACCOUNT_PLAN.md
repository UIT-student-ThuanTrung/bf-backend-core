# Kế hoạch Triển khai US-02: Tạo tài khoản nhân viên nội bộ (Staff PIN Registration)

## 1. Tổng quan & Ngữ cảnh Nghiệp vụ (Context & Business Goal)

### 1.1. Đối tượng & Nhu cầu (User Story)
* **Actor:** Chủ cửa hàng (`OWNER`) đã đăng nhập vào Web Admin của gian hàng (Ví dụ: `trasuatac`).
* **Mục tiêu:** Tạo tài khoản cho nhân viên ca trực với tên đơn giản (`username`) và mã PIN 4 số.
* **Lý do (Why):** Trong môi trường F&B vận hành thực tế tại quầy, nhân viên thu ngân, phụ bếp, thủ kho thường xuyên đổi ca trên cùng một thiết bị (máy POS bán hàng, tablet bếp KDS, điện thoại kiểm kho). Nhân viên không cần nhớ email hay mật khẩu dài dòng mà chỉ cần nhập tên ngắn và mã PIN 4 số để vào ca cực nhanh.

### 1.2. Tiêu chí nghiệm thu (Acceptance Criteria - Given / When / Then)
* **Given (Cho trước):** Đã đăng nhập Web Admin với quyền `OWNER` của gian hàng (`tenant_id`).
* **When (Khi):** Chủ shop chọn "Thêm nhân viên", nhập `Username` (VD: `thuong`), `Họ tên` (VD: `Nguyễn Thị Thương`), `Mã PIN` (4 số, VD: `1234`) và chọn Vai trò (`CASHIER` / `KITCHEN` / `STOREKEEPER`).
* **Then (Thì):**
  1. Mã PIN được băm an toàn bằng **BCrypt** trước khi lưu vào cột `password_hash`.
  2. Ràng buộc toàn vẹn: `UNIQUE(tenant_id, LOWER(username))` — Đảm bảo trong cùng 1 quán không được trùng tên nhân viên, nhưng 2 quán khác nhau được phép đặt tên nhân viên trùng nhau (Multi-tenant isolation).
  3. Gán đúng vai trò vào bảng `user_roles`.
  4. Trả về kết quả qua chuẩn `ApiResponse<StaffResponse>`.

---

## 2. Phân rã công việc (Jira / Linear Tasks Breakdown)

Theo bảng phân công công việc:
* **Task #14:** Lập trình API `POST /api/v1/users/staff` trong `auth-service`.
* **Task #15:** Viết Flyway migration script BCrypt & ràng buộc `UNIQUE(tenant_id, username)`.
* **Task #16:** Dựng giao diện Web Form "Tạo nhân viên" trên Web Admin (Next.js) *(Đặc tả API Contract cho Frontend)*.

---

## 3. Kế hoạch triển khai theo từng Phase (Phased Implementation Plan)

```
┌────────────────────────────────────────────────────────────────────────┐
│ Phase 1: Database Migration & Multi-tenant Index (Task #15)            │
│   ├── Migration V3__staff_unique_username_per_tenant.sql               │
│   └── Đảm bảo ràng buộc UNIQUE(tenant_id, LOWER(username))             │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │
┌───────────────────────────────────▼────────────────────────────────────┐
│ Phase 2: DTOs & Validation Design (Java 21 Records)                    │
│   ├── Enum StaffRole (CASHIER, KITCHEN, STOREKEEPER)                   │
│   ├── CreateStaffRequest (Regex 4-digit PIN, Valid username)           │
│   └── StaffResponse record (Whitelisting an toàn, không lộ PIN)        │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │
┌───────────────────────────────────▼────────────────────────────────────┐
│ Phase 3: MapStruct & Repository Updates                                │
│   ├── StaffMapper interface (User -> StaffResponse)                    │
│   └── UserRepository query methods (Check tenant_id + username)        │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │
┌───────────────────────────────────▼────────────────────────────────────┐
│ Phase 4: Service Layer & Business Logic (Task #14)                     │
│   ├── Validate Tenant tồn tại & đang ACTIVE                            │
│   ├── Validate không trùng username trong tenant                       │
│   ├── Mã hóa PIN 4 số bằng BCryptPasswordEncoder                       │
│   ├── Gán UserRole tương ứng trong bảng user_roles                     │
│   └── Quản lý Transaction an toàn                                      │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │
┌───────────────────────────────────▼────────────────────────────────────┐
│ Phase 5: Controller & ApiResponse Envelope                             │
│   ├── StaffController: POST /api/v1/users/staff                        │
│   ├── Trích xuất tenant_id từ Header X-Tenant-Id / SecurityContext      │
│   └── Trả về ApiResponse<StaffResponse> chuẩn hóa                      │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │
┌───────────────────────────────────▼────────────────────────────────────┐
│ Phase 6: Automated Testing & Verification                              │
│   ├── Unit test Mockito (Happy path, Duplicate, Multi-tenant, PIN sai) │
│   └── Build & test toàn bộ hệ thống                                    │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │
┌───────────────────────────────────▼────────────────────────────────────┐
│ Phase 7: API Contract Specification for Web Admin (Next.js - Task #16) │
│   └── Cung cấp Swagger/JSON contract cho màn hình Web Form             │
└────────────────────────────────────────────────────────────────────────┘
```

---

### Chi tiết từng Phase:

### Phase 1: Database Migration & Schema Index (Task #15)
* **File:** `auth-service/src/main/resources/db/migration/V3__staff_unique_username_per_tenant.sql`
* **Mục tiêu:**
  * Hiện tại schema `V1` đã có `uk_user_tenant_username UNIQUE(tenant_id, username)`.
  * Tuy nhiên, để tránh trường hợp nhân viên nhập `Thuong` và `thuong` gây xung đột khi đăng nhập POS, ta tạo **Index case-insensitive**:
    ```sql
    CREATE UNIQUE INDEX IF NOT EXISTS uk_users_tenant_username_lower 
    ON users (tenant_id, LOWER(username)) 
    WHERE tenant_id IS NOT NULL;
    ```
  * Thêm constraint kiểm tra vai trò hợp lệ:
    ```sql
    ALTER TABLE users ADD CONSTRAINT chk_user_role_code 
    CHECK (role_code IN ('OWNER', 'CASHIER', 'KITCHEN', 'STOREKEEPER'));
    ```

### Phase 2: DTOs & Validation Design (Java 21 Records)
* **File:** `auth-service/src/main/java/com/bf/auth/dto/request/CreateStaffRequest.java`
  ```java
  public record CreateStaffRequest(
      @NotBlank(message = "Username is required")
      @Pattern(regexp = "^[a-zA-Z0-9_]{3,30}$", message = "Username must be 3-30 alphanumeric characters")
      String username,

      @NotBlank(message = "PIN is required")
      @Pattern(regexp = "^\\d{4}$", message = "PIN must be exactly 4 digits")
      String pin,

      @NotBlank(message = "Full name is required")
      @Size(max = 100, message = "Full name must not exceed 100 characters")
      String fullName,

      @NotNull(message = "Staff role is required")
      StaffRole role
  ) {}
  ```
* **Enum:** `StaffRole.java` (`CASHIER`, `KITCHEN`, `STOREKEEPER`) — *Tuyệt đối không cho phép gán role `OWNER` qua API này.*
* **Response DTO:** `StaffResponse.java` (record)
  * Thuộc tính: `id`, `tenantId`, `username`, `fullName`, `roleCode`, `status`, `createdAt`.
  * *Bảo mật:* Tuyệt đối không chứa `pin` hoặc `passwordHash`.

### Phase 3: MapStruct & Repository Updates
* **Mapper:** `StaffMapper.java` (dùng MapStruct cho chiều `User` $\rightarrow$ `StaffResponse`).
* **Repository:** Bổ sung method trong `UserRepository`:
  * `boolean existsByTenantIdAndUsernameIgnoreCase(UUID tenantId, String username);`

### Phase 4: Service Layer Implementation (Task #14)
* **Interface:** `StaffService`
  ```java
  public interface StaffService {
      StaffResponse createStaff(UUID tenantId, CreateStaffRequest request);
  }
  ```
* **Implementation:** `StaffServiceImpl`
  1. Kiểm tra `tenantRepository.findById(tenantId)`: nếu không tồn tại hoặc inactive $\rightarrow$ ném `ResourceNotFoundException`.
  2. Kiểm tra `userRepository.existsByTenantIdAndUsernameIgnoreCase(tenantId, request.username())`: nếu đã tồn tại $\rightarrow$ ném `DuplicateResourceException("Username '" + request.username() + "' is already in use in this store")`.
  3. Băm PIN: `String passwordHash = passwordEncoder.encode(request.pin());`
  4. Khởi tạo `User` Entity:
     - `tenantId`: `tenantId`
     - `username`: `request.username().toLowerCase().trim()`
     - `passwordHash`: `passwordHash`
     - `fullName`: `request.fullName().trim()`
     - `roleCode`: `request.role().name()`
     - `status`: `UserStatus.ACTIVE`
  5. Lưu `User` vào `userRepository`.
  6. Gán vai trò trong `userRoleRepository`: tìm `Role` tương ứng từ `roleRepository` và lưu `UserRole`.
  7. Map sang `StaffResponse` qua `StaffMapper` và trả về.

### Phase 5: Controller & ApiResponse Envelope
* **File:** `auth-service/src/main/java/com/bf/auth/controller/StaffController.java`
* **Endpoint:** `POST /api/v1/users/staff`
* **Headers:** `@RequestHeader("X-Tenant-Id") UUID tenantId`
* **Response:**
  ```java
  @PostMapping
  public ResponseEntity<ApiResponse<StaffResponse>> createStaff(
          @RequestHeader("X-Tenant-Id") UUID tenantId,
          @Valid @RequestBody CreateStaffRequest request
  ) {
      StaffResponse response = staffService.createStaff(tenantId, request);
      return ResponseEntity.status(HttpStatus.CREATED)
              .body(ApiResponse.created(response, "Staff account created successfully"));
  }
  ```

### Phase 6: Automated Testing & Verification
Xây dựng `StaffServiceTest` bao phủ 6 trường hợp kiểm thử quan trọng:
1. **Happy Path:** Tạo nhân viên Thu ngân (`CASHIER`) với PIN 4 số $\rightarrow$ thành công, PIN được hash BCrypt, role gán đúng.
2. **Multi-tenant Isolation:** Hai quán khác nhau cùng tạo username `thungan1` $\rightarrow$ Cả hai đều thành công.
3. **Duplicate Username:** Cùng 1 quán tạo 2 nhân viên cùng username `thungan1` $\rightarrow$ ném `DuplicateResourceException`.
4. **Invalid PIN Format:** PIN không đủ 4 số hoặc chứa chữ cái $\rightarrow$ ném validation error.
5. **Role Restriction:** Chặn việc truyền role không hợp lệ.
6. **Tenant Not Found:** `tenantId` không tồn tại trong hệ thống $\rightarrow$ ném `ResourceNotFoundException`.

### Phase 7: Đặc tả API Contract cho Frontend Web Admin (Task #16 - Next.js)
Cung cấp JSON Schema & payload mẫu để đội ngũ Frontend dựng Form "Thêm nhân viên":
* Request Body mẫu:
  ```json
  {
    "username": "thuong",
    "pin": "1234",
    "fullName": "Nguyễn Thị Thương",
    "role": "CASHIER"
  }
  ```
* Header: `X-Tenant-Id: b2e4e418-fd57-4ef2-a57b-03182d63a602`
* Response mẫu:
  ```json
  {
    "success": true,
    "code": 201,
    "message": "Staff account created successfully",
    "data": {
      "id": "7f30ea9e-2df0-4cec-a0c7-6a151470f5b8",
      "tenantId": "b2e4e418-fd57-4ef2-a57b-03182d63a602",
      "username": "thuong",
      "fullName": "Nguyễn Thị Thương",
      "roleCode": "CASHIER",
      "status": "ACTIVE",
      "createdAt": "2026-10-09T00:15:00Z"
    },
    "timestamp": "2026-10-09T00:15:01Z"
  }
  ```
