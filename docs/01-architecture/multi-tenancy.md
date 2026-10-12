# 🏢 Kiến Trúc Đa Khách Thuê & Chống Lọt Dữ Liệu (Multi-Tenancy & Data Isolation)

## 1. Mô Hình Multi-Tenancy Trong Hệ Thống

Trong hệ thống F&B SaaS, nhiều thương hiệu và cửa hàng cùng hoạt động trên một hệ thống hạ tầng chung. Hệ thống `bf-backend-core` áp dụng mô hình:

> **Shared Database, Shared Schema với Cột Phân Vùng (`tenant_id`)**

- **Lợi ích:** Tối ưu hóa chi phí vận hành máy chủ cơ sở dữ liệu, việc triển khai và chạy migration (Flyway) đồng bộ cho toàn bộ khách hàng được thực hiện trong một lần chạy duy nhất.
- **Thách thức:** Rủi ro lọt dữ liệu giữa các khách hàng (Cross-tenant Data Leakage) nếu lập trình viên viết thiếu điều kiện `tenant_id` trong câu lệnh truy vấn.

---

## 2. Mô Hình Phân Cấp Định Danh (Identity & Tenant Hierarchy)

Kiến trúc định danh mô phỏng theo mô hình SaaS KiotViet gồm 3 cấp bậc:

```mermaid
classDiagram
    class UserOwner {
        UUID id
        String email
        String phone
        String fullName
        UUID tenantId "Primary Store (hoặc null ban đầu)"
        String roleCode "OWNER"
        UserStatus status "PENDING_STORE -> ACTIVE"
    }

    class TenantStore {
        UUID id "Tenant ID"
        String tenantCode "Mã quán duy nhất (e.g. trasuatac)"
        String tenantName
        UUID ownerId "Liên kết tới UserOwner.id"
        TenantStatus status "ACTIVE"
    }

    class StaffUser {
        UUID id
        UUID tenantId "Bắt buộc gắn với 1 Store cụ thể"
        String username "Tên đăng nhập (e.g. thuong)"
        String passwordHash "BCrypt PIN 4 số"
        String roleCode "CASHIER / KITCHEN / STOREKEEPER"
        UserStatus status "ACTIVE"
    }

    UserOwner "1" --> "1..*" TenantStore : sở hữu (owner_id)
    TenantStore "1" --> "0..*" StaffUser : trực thuộc (tenant_id)
```

1. **Chủ quán (Owner Account):** 
   - Định danh cá nhân bằng Email, Số điện thoại.
   - Khi vừa đăng ký tài khoản (Bước 1), `tenant_id` mang giá trị `NULL`, trạng thái là `PENDING_STORE`.
   - Bằng chứng: Migration [`V2__allow_nullable_tenant_id.sql`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/resources/db/migration/V2__allow_nullable_tenant_id.sql).
2. **Gian hàng / Cửa hàng (Tenant / Store):**
   - Đại diện cho 1 chi nhánh kinh doanh thực tế, có mã gian hàng độc lập (`tenant_code`, ví dụ: `trasuatac`, `phogiastruyen`).
   - Có cột `owner_id` tham chiếu đến tài khoản chủ quán. Một chủ quán có thể sở hữu nhiều gian hàng.
   - Bằng chứng: Migration [`V4__add_owner_id_to_tenants.sql`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/resources/db/migration/V4__add_owner_id_to_tenants.sql).
3. **Nhân viên nội bộ (Staff User):**
   - Phục vụ ca làm việc tại điểm bán (Thu ngân, Bếp, Kho).
   - Đăng nhập bằng `username` đơn giản và mã PIN 4 số (được băm bằng BCrypt).
   - Bắt buộc phải có `tenant_id` không được null.

---

## 3. Cơ Chế Cô Lập Không Gian Tên (Namespace Isolation)

### Vấn đề: Trùng tên đăng nhập giữa các quán khác nhau
Ở các quán khác nhau, nhân viên hoàn toàn có thể có cùng tên gọi (ví dụ: quán Trà Sữa Tắc có thu ngân tên `thuong`, quán Phở Gia Truyền cũng có thu ngân tên `thuong`). Nếu ràng buộc `UNIQUE(username)` trên toàn bộ bảng `users`:
- Quán thứ hai sẽ không thể tạo được tài khoản cho nhân viên của mình.

### Giải pháp: Ràng buộc duy nhất theo từng Tenant
Hệ thống triển khai Unique Partial Index trên cặp `(tenant_id, LOWER(username))`:

```sql
-- Trích từ file V3__staff_unique_username_per_tenant.sql
CREATE UNIQUE INDEX IF NOT EXISTS uk_users_tenant_username_lower 
ON users (tenant_id, LOWER(username)) 
WHERE tenant_id IS NOT NULL;
```

**Ý nghĩa:**
- `Tenant A` tạo nhân viên `thuong` -> Thành công.
- `Tenant B` tạo nhân viên `thuong` -> Vẫn thành công, không bị xung đột.
- `Tenant A` tạo tiếp nhân viên `thuong` -> Bị chặn bởi hệ thống với ngoại lệ [`DuplicateResourceException`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/exception/DuplicateResourceException.java).

---

## 4. Nguyên Tắc Phòng Chống Lọt Dữ Liệu (Anti-Data Leakage / IDOR Prevention)

Để ngăn chặn các lỗ hổng bảo mật nghiêm trọng (OWASP BOLA / Broken Object Level Authorization), mọi developer bắt buộc phải tuân theo 3 nguyên tắc sau khi viết code:

### Nguyên tắc 1: Luôn truyền và kiểm tra `tenant_id` tại tầng Repository
Không bao giờ dùng các hàm tìm kiếm chỉ theo ID nếu bảng đó thuộc về một Tenant:

```java
// ❌ NGUY HIỂM: Dễ bị tấn công IDOR nếu kẻ xấu truyền ID của tenant khác
Optional<User> user = userRepository.findById(userId);

// ✅ AN TOÀN: Bắt buộc kèm điều kiện tenantId
Optional<User> user = userRepository.findByTenantIdAndUsernameIgnoreCase(tenantId, username);
```

### Nguyên tắc 2: Phản hồi lỗi phải là `404 Not Found`, không dùng `403 Forbidden` khi tìm tài nguyên chéo
- Nếu trả về `403 Forbidden`: Kẻ tấn công sẽ biết rằng ID đó **thực sự tồn tại** trên hệ thống (chỉ là mình không có quyền xem), từ đó tiến hành dò quét ID (Resource Enumeration).
- Nếu trả về `404 ResourceNotFoundException`: Hệ thống hành xử như thể tài nguyên đó **hoàn toàn không tồn tại** trong không gian của tenant hiện tại, triệt tiêu nguy cơ rò rỉ thông tin.

### Nguyên tắc 3: Bảo vệ header `X-Tenant-Id`
- Header `X-Tenant-Id` được client (Web POS, Mobile) gửi kèm trên các API cần ngữ cảnh gian hàng (như [`StaffController.java#L37`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/controller/StaffController.java#L37)).
- Tầng Service phải xác thực rằng `tenant_id` này tồn tại trong cơ sở dữ liệu và đang ở trạng thái `ACTIVE` trước khi thực hiện bất kỳ nghiệp vụ nào tiếp theo.

---

## 5. Danh Sách Migration Scripts Đã Được Kiểm Chứng

Toàn bộ lược đồ multi-tenant của `auth-service` được xây dựng có kiểm soát qua Flyway:
1. [`V1__init_auth_schema.sql`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/resources/db/migration/V1__init_auth_schema.sql): Khởi tạo các bảng `tenants`, `users`, `roles`, `user_roles`.
2. [`V2__allow_nullable_tenant_id.sql`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/resources/db/migration/V2__allow_nullable_tenant_id.sql): Cho phép `tenant_id` null để phục vụ tài khoản chủ quán khi chưa tạo gian hàng.
3. [`V3__staff_unique_username_per_tenant.sql`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/resources/db/migration/V3__staff_unique_username_per_tenant.sql): Thiết lập Unique Index `(tenant_id, LOWER(username))` và ràng buộc các role nội bộ hợp lệ (`OWNER`, `CASHIER`, `KITCHEN`, `STOREKEEPER`).
4. [`V4__add_owner_id_to_tenants.sql`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/resources/db/migration/V4__add_owner_id_to_tenants.sql): Bổ sung cột `owner_id` trong bảng `tenants` cho phép 1 chủ quán quản lý nhiều gian hàng.

---

## 6. Cơ Chế Cô Lập Tự Động Với Hibernate `@Filter` (Tầng ORM)

Để củng cố nguyên tắc **Phòng thủ đa tầng (Defense-in-Depth)** và triệt tiêu nguy cơ bỏ sót `tenant_id` trong các câu query SELECT, hệ thống triển khai cơ chế lọc cấp session:

```mermaid
flowchart LR
    HttpReq["HTTP Request\n(Header: X-Tenant-Id)"] --> ContextFilter["TenantContextFilter\n(Gán & Giải phóng ThreadLocal)"]
    ContextFilter --> ServiceCall["@Transactional Service Layer"]
    ServiceCall --> Aspect["TenantFilterAspect\n(session.enableFilter('tenantFilter'))"]
    Aspect --> HQL["Hibernate HQL/JPQL Engine"]
    HQL --> SQL["SQL Query sinh ra:\nSELECT ... WHERE tenant_id = ?"]
```

### Các thành phần chính:
1. **[`BaseTenantEntity`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/entity/BaseTenantEntity.java):** Lớp cơ sở chứa `@FilterDef` và `@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")`. Mọi Entity nghiệp vụ đa khách thuê đều kế thừa từ lớp này.
2. **[`TenantContext`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/multitenancy/TenantContext.java):** Quản lý `ThreadLocal<UUID>` cho `tenantId` và cờ `systemScope`, cung cấp các tiện ích scoped execution (`executeAsSystem`, `executeForTenant`).
3. **[`TenantFilterAspect`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/multitenancy/TenantFilterAspect.java):** AOP Aspect tự động kích hoạt Hibernate filter trên `Session` hiện tại khi thực thi các phương thức Service / Repository / `@Transactional`.
4. **[`TenantEntityListener`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/multitenancy/TenantEntityListener.java):** JPA EntityListener tự động điền `tenantId` từ context khi `INSERT` (`@PrePersist`).
5. **[`TenantContextFilter`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/src/main/java/com/bf/auth/multitenancy/TenantContextFilter.java):** HTTP Filter đọc header `X-Tenant-Id`, kiểm tra UUID và giải phóng `TenantContext` trong khối `finally`.

