# Báo Cáo Sửa Lỗi Lỗ Hổng 6: Mở Rộng Hệ Thống Phân Quyền F&B POS Theo Role Chuẩn

> **Đường dẫn tệp:** [`docs/security/REMEDIATION_GAP_3_ROLE_EXPANSION.md`](file:///d:/bf-backend-core/docs/security/REMEDIATION_GAP_3_ROLE_EXPANSION.md)  
> **Mã Commit:** Commit 3 (Phần 3/4 Lộ trình khắc phục an ninh)  
> **Phạm vi tác động:** `auth-service` (Enum `StaffRole`, Flyway migration `V5__seed_manager_and_waiter_roles.sql`)

---

## 🎯 1. Vấn Đề Trước Khi Sửa (Lỗ Hổng An Ninh)

* **Hiện trạng cũ:**
  * Hệ thống ban đầu chỉ hỗ trợ 3 vai trò thô: `OWNER`, `MANAGER`, `STAFF` (hoặc thiếu các vị trí nghiệp vụ quan trọng trong nhà hàng như `WAITER` và `MANAGER` trong enum nhân viên).
  * Điều này dẫn đến tình trạng gộp chung quyền hạn (Over-privileged): nhân viên phục vụ bàn và nhân viên thu ngân tiền mặt có thể có chung quyền hạn, không thể tách biệt ai được quyền hủy hóa đơn/chiết khấu (`CASHIER`) và ai chỉ được xem bàn/order món (`WAITER`).
* **Giải pháp thống nhất:**
  * Thay vì tạo thêm các bảng phân quyền phức tạp làm nặng truy vấn JOIN database, mở rộng trực tiếp hệ thống Role theo các vị trí công việc chuẩn hóa của ngành F&B POS.

---

## 🛠️ 2. Các Thay Đổi Kỹ Thuật Đã Triển Khai

### 1. Cập nhật Enum nghiệp vụ ([`StaffRole.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/entity/enums/StaffRole.java))
Bổ sung đầy đủ 5 vị trí nhân viên vận hành nhà hàng/quán cafe:
```java
public enum StaffRole {
    MANAGER,      // Quản lý cửa hàng (Quản lý nhân viên, xem báo cáo, sửa menu)
    CASHIER,      // Thu ngân (Mở/đóng ca, thanh toán, in bill, hủy món)
    WAITER,       // Nhân viên phục vụ (Xem sơ đồ bàn, mở bàn, order món cho khách)
    KITCHEN,      // Bếp / Pha chế (Xem màn hình KDS, cập nhật món xong)
    STOREKEEPER   // Thủ kho (Kiểm kê, nhập/xuất nguyên vật liệu)
}
```

### 2. Bổ sung Flyway Migration ([`V5__seed_manager_and_waiter_roles.sql`](file:///d:/bf-backend-core/auth-service/src/main/resources/db/migration/V5__seed_manager_and_waiter_roles.sql))
Tự động nạp các bản ghi vai trò mới vào bảng `roles` của PostgreSQL:
```sql
INSERT INTO roles (role_code, role_name, description) VALUES
('MANAGER', 'Quản lý cửa hàng', 'Quản lý nhân viên, xem báo cáo doanh thu, cấu hình thực đơn'),
('WAITER', 'Nhân viên phục vụ', 'Xem sơ đồ bàn, mở bàn, gọi món và chuyển bàn')
ON CONFLICT (role_code) DO NOTHING;
```

---

## 📊 3. Ma Trận Quyền Hạn Trong Toàn Hệ Thống

| Vai trò (Role) | Thẩm quyền trong API & Controller |
| :--- | :--- |
| `ROLE_OWNER` | Toàn quyền cấu hình gian hàng, quản lý mọi nhân sự, xóa danh mục (`@PreAuthorize("hasRole('OWNER')")`). |
| `ROLE_MANAGER` | Quản lý nhân viên cửa hàng, tạo/sửa món ăn và danh mục (`@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")`). |
| `ROLE_CASHIER` | Tạo hóa đơn, thanh toán, áp dụng khuyến mãi, xem bàn. |
| `ROLE_WAITER` | Xem sơ đồ bàn, chọn bàn, ghi order món gửi vào bếp. |
| `ROLE_KITCHEN` | Chỉ xem màn hình KDS và đổi trạng thái món (Đang làm $\rightarrow$ Hoàn thành). |
| `ROLE_STOREKEEPER` | Quản lý kho, nhập/xuất nguyên liệu tồn kho. |

---

## 🧪 4. Kết Quả Xác Minh
* Bộ kiểm thử `auth-service:test` chạy thành công 100%, xác nhận quy trình đăng ký, mã hóa mật khẩu và cấp phát JWT cho các Role mới hoạt động ổn định.
