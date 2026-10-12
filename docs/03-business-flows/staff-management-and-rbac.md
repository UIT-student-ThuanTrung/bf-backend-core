# 👥 Luồng Nghiệp Vụ: Quản Lý Nhân Viên & Phân Quyền Nội Bộ (Staff Management & RBAC)

## 1. Bối Cảnh Nghiệp Vụ (US-02)

Trong môi trường kinh doanh F&B:
- Nhân viên thu ngân, nhân viên bếp hoặc nhân viên kho thường không sử dụng email cá nhân phức tạp để đăng nhập.
- Họ cần một tài khoản đơn giản gồm **Tên đăng nhập nội bộ** (ví dụ: `thuong`, `bep1`, `kho_a`) và **Mã PIN 4 số** (ví dụ: `1234`) để đăng nhập nhanh chóng trên màn hình cảm ứng của thiết bị POS/KDS khi vào ca.

---

## 2. Các Vai Trò Trong Hệ Thống (Role-Based Access Control - RBAC)

Bảng phân quyền nội bộ được giới hạn chặt chẽ theo cấu hình tại [`V3__staff_unique_username_per_tenant.sql`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/resources/db/migration/V3__staff_unique_username_per_tenant.sql):

| Mã Quyền (`role_code`) | Đối tượng sử dụng | Quyền hạn nghiệp vụ dự kiến |
| :--- | :--- | :--- |
| **`OWNER`** | Chủ gian hàng | Toàn quyền quản trị chi nhánh, xem báo cáo doanh thu, tạo nhân viên mới. |
| **`CASHIER`** | Nhân viên thu ngân | Thao tác trên Web POS: Mở ca, chọn bàn, tạo đơn hàng, áp dụng khuyến mãi, in hóa đơn thanh toán. |
| **`KITCHEN`** | Nhân viên bếp / pha chế | Thao tác trên Tablet KDS: Xem danh sách món cần chế biến, đổi trạng thái món (Đang làm -> Đã xong). |
| **`STOREKEEPER`**| Nhân viên thủ kho | Thao tác kiểm kê, nhập kho nguyên vật liệu, cảnh báo hết hàng. |

---

## 3. Sơ Đồ Trình Tự Tạo Tài Khoản Nhân Viên (Sequence Diagram)

```mermaid
sequenceDiagram
    actor Owner as Chủ Quán (Admin Portal)
    participant Gateway as api-gateway :8080
    participant Auth as auth-service :8083
    participant DB as PostgreSQL (auth_db)

    Owner ->> Gateway: POST /api/v1/auth/staffs\nHeader: X-Tenant-Id: "UUID-Store"\nBody: {username: "thuong", pin: "1234", fullName: "Thương", role: "CASHIER"}
    
    Gateway ->> Auth: Forward request + X-Tenant-Id header
    
    Auth ->> DB: findById(tenantId)
    alt Không tìm thấy gian hàng
        Auth -->> Owner: 404 Not Found ("Store not found with ID")
    else Gian hàng bị khóa (status != ACTIVE)
        Auth -->> Owner: 400 Bad Request ("Store is not active. Cannot add staff.")
    end
    
    Auth ->> DB: existsByTenantIdAndUsernameIgnoreCase(tenantId, "thuong")
    alt Username đã tồn tại trong CÙNG gian hàng này
        Auth -->> Owner: 409 Conflict ("Username 'thuong' is already in use in this store")
    end
    
    Auth ->> Auth: passwordEncoder.encode("1234") -> BCrypt Hash
    Auth ->> DB: INSERT users (tenant_id=tenantId, username='thuong', password_hash=hash, role_code='CASHIER', status='ACTIVE')
    Auth ->> DB: INSERT user_roles (user_id, role_id)
    
    Auth -->> Owner: 201 Created StaffResponse {userId, tenantId, username: "thuong", roleCode: "CASHIER"}
```

---

## 4. Các Trường Hợp Kiểm Thử & Chống Lỗi (Edge Cases)

1. **Trùng Username Khác Cửa Hàng (Cho Phép):**
   - Quán A đã có nhân viên `thuong`.
   - Quán B gọi `POST /api/v1/auth/staffs` tạo nhân viên `thuong` -> **Thành công** nhờ Unique Index `(tenant_id, LOWER(username))`.
2. **Trùng Username Trong Cùng Cửa Hàng (Bị Chặn):**
   - Quán A gọi tạo tiếp nhân viên `thuong` (hoặc `THUONG`) -> **Bị chặn**, trả về `409 Conflict`.
3. **Mã PIN Sai Định Dạng:**
   - Nếu client gửi mã PIN chứa chữ cái hoặc độ dài khác 4 số (ví dụ: `123`, `12345`) -> Bị chặn ngay tại tầng Controller bởi annotation `@Pattern(regexp = "^\\d{4}$")` trên [`CreateStaffRequest.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/dto/request/CreateStaffRequest.java).
4. **Mã Hóa An Toàn:**
   - Mã PIN 4 số không bao giờ được lưu plaintext trong database. Hệ thống luôn mã hóa thông qua `PasswordEncoder.encode(pin)` trước khi lưu vào cột `password_hash`.

---

## 5. Mã Nguồn Tham Chiếu
- Controller: [`StaffController.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/StaffController.java)
- Service logic: [`StaffServiceImpl.java#L41-L96`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/service/impl/StaffServiceImpl.java#L41-L96)
- Test cases: [`StaffServiceTest.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/test/java/com/bf/auth/service/StaffServiceTest.java)

