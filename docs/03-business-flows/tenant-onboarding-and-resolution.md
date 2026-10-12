# 🔄 Luồng Nghiệp Vụ: Đăng Ký Gian Hàng & Định Danh Cửa Hàng (Onboarding & Resolution)

## 1. Bối Cảnh Nghiệp Vụ

Tài liệu này đặc tả chi tiết 2 luồng nghiệp vụ nền tảng:
- **US-01 (Tenant Onboarding):** Quy trình đăng ký tài khoản chủ quán và mở gian hàng kinh doanh mới theo phong cách SaaS KiotViet.
- **US-03 (Tenant Resolution):** Quy trình xác định và kiểm tra cửa hàng làm việc trên các thiết bị dùng chung (máy POS bán hàng, máy tính bảng bếp KDS, máy quét mã vạch kho).

---

## 2. Luồng 1: Đăng Ký Tài Khoản Chủ Quán & Khởi Tạo Gian Hàng (US-01)

### 2.1. Điều Kiện Tiên Quyết & Dữ Liệu Đầu Vào
- Email và Số điện thoại chưa từng được đăng ký trong hệ thống.
- Mã gian hàng (`tenantCode`) là duy nhất trên toàn hệ thống (không phân biệt hoa thường, chỉ chứa chữ cái và số).

### 2.2. Sơ Đồ Trình Tự Thực Thi (Sequence Diagram)

```mermaid
sequenceDiagram
    actor Owner as Chủ Quán (Frontend)
    participant Gateway as api-gateway :8080
    participant Auth as auth-service :8083
    participant DB as PostgreSQL (auth_db)

    Note over Owner, DB: BƯỚC 1: ĐĂNG KÝ TÀI KHOẢN CÁ NHÂN
    Owner ->> Gateway: POST /api/v1/auth/registration/account\n{email, phone, fullName}
    Gateway ->> Auth: Forward request
    Auth ->> DB: Kiểm tra existsByEmail & existsByPhone
    alt Email hoặc Phone đã tồn tại
        Auth -->> Owner: 409 Conflict ("Email or phone already registered")
    else Hợp lệ
        Auth ->> DB: INSERT users (status='PENDING_STORE', tenant_id=NULL)
        Auth -->> Owner: 201 Created {userId: "UUID-Owner", status: "PENDING_STORE"}
    end

    Note over Owner, DB: BƯỚC 2: KHỞI TẠO CỬA HÀNG & KÍCH HOẠT
    Owner ->> Gateway: POST /api/v1/auth/registration/store\n{ownerId, tenantCode, tenantName, password}
    Gateway ->> Auth: Forward request
    Auth ->> DB: SELECT user WHERE id=ownerId
    Auth ->> DB: Kiểm tra existsByTenantCode(tenantCode)
    alt Mã quán đã tồn tại
        Auth -->> Owner: 409 Conflict ("Tenant code already in use")
    else Hợp lệ
        Auth ->> DB: INSERT tenants (tenant_code, owner_id=ownerId, status='ACTIVE')
        Auth ->> Auth: BCrypt.hash(password)
        Auth ->> DB: UPDATE users SET tenant_id=tenantId, status='ACTIVE'
        Auth ->> DB: Gán role 'OWNER' trong user_roles
        Auth -->> Owner: 201 Created {tenantId, tenantCode, status: "ACTIVE"}
    end
```

### 2.3. Mã Nguồn Tham Chiếu
- Controller: [`TenantRegistrationController.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/TenantRegistrationController.java)
- Service logic: [`TenantRegistrationServiceImpl.java#L38-L107`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/service/impl/TenantRegistrationServiceImpl.java#L38-L107)

---

## 3. Luồng 2: Chủ Quán Tạo Thêm Chi Nhánh / Gian Hàng Mới (Multi-Store)

### 3.1. Ý Nghĩa Nghiệp Vụ
Một chủ quán đã hoàn thành Bước 1 và Bước 2 có nhu cầu mở thêm chi nhánh thứ hai hoặc cửa hàng khác mang thương hiệu mới mà không cần đăng ký lại tài khoản cá nhân.

### 3.2. Sơ Đồ Trình Tự Thực Thi

```mermaid
sequenceDiagram
    actor Owner as Chủ Quán Đã Có Tài Khoản
    participant Auth as auth-service :8083
    participant DB as PostgreSQL (auth_db)

    Owner ->> Auth: POST /api/v1/auth/registration/store\n{ownerId: "UUID-Owner-Hiện-Có", tenantCode: "trasuatac-cn2", tenantName: "Chi Nhánh 2"}
    Auth ->> DB: SELECT user WHERE id=ownerId
    Auth ->> DB: Kiểm tra existsByTenantCode("trasuatac-cn2")
    Auth ->> DB: INSERT tenants (tenant_code='trasuatac-cn2', owner_id=ownerId, status='ACTIVE')
    Note over Auth, DB: Vì user đã có tenant_id (Primary Store),<br/>hệ thống KHÔNG ghi đè tenant_id gốc của User
    Auth -->> Owner: 201 Created {tenantId: "UUID-Store-2", tenantCode: "trasuatac-cn2"}
```

---

## 4. Luồng 3: Định Danh Cửa Hàng Trên Thiết Bị Dùng Chung (US-03)

### 4.1. Bối Cảnh Nghiệp Vụ
Tại quầy thu ngân (POS) hoặc khu vực chế biến bếp (KDS), thiết bị thường là máy tính bảng hoặc máy tính dùng chung cho nhiều ca làm việc:
1. Thiết bị khi mới cài đặt sẽ yêu cầu nhân viên nhập **Mã cửa hàng** (`tenantCode`, ví dụ: `trasuatac`).
2. Client gọi API `POST /api/v1/auth/tenants/resolve` để xác minh cửa hàng có tồn tại và đang hoạt động.
3. Nếu thành công, Client lưu `tenantId` vào LocalStorage của trình duyệt/thiết bị để tự động đính kèm vào header `X-Tenant-Id` cho toàn bộ các thao tác bán hàng, gọi món sau đó.

### 4.2. Sơ Đồ Trình Tự Thực Thi

```mermaid
sequenceDiagram
    actor Staff as Nhân Viên Tại POS / KDS
    participant POS as Client Web POS / Tablet
    participant Gateway as api-gateway :8080
    participant Auth as auth-service :8083
    participant DB as PostgreSQL (auth_db)

    Staff ->> POS: Nhập mã gian hàng (tenantCode = "trasuatac")
    POS ->> Gateway: POST /api/v1/auth/tenants/resolve\n{tenantCode: "trasuatac"}
    Gateway ->> Auth: Forward request
    Auth ->> DB: findByTenantCodeIgnoreCase("trasuatac")
    alt Không tìm thấy mã quán
        Auth -->> POS: 404 Not Found ("Store not found with code: trasuatac")
    else Tìm thấy nhưng status != ACTIVE (Bị tạm khóa)
        Auth -->> POS: 400 Bad Request ("Store 'trasuatac' is not active")
    else Hợp lệ & Đang hoạt động
        Auth -->> POS: 200 OK {tenantId: "UUID-Store", tenantCode: "trasuatac", status: "ACTIVE"}
        POS ->> POS: Lưu tenantId vào LocalStorage
        POS -->> Staff: Chuyển sang màn hình Đăng Nhập Ca Làm Việc (Nhập PIN)
    end
```

### 4.3. Mã Nguồn Tham Chiếu
- Controller: [`TenantResolutionController.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/TenantResolutionController.java)
- Service logic: [`TenantResolutionServiceImpl.java#L28-L46`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/service/impl/TenantResolutionServiceImpl.java#L28-L46)

